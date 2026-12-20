import { useEffect, useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJson, postJson } from '../../api/client';
import { KEYS, afterSetupWrite } from '../../api/keys';
import { POLL } from '../../api/query';
import type {
  WireBackupsTestRestoreStatus,
  WireIssuesAcks,
  WireLive,
  WireOnboardingWizard,
  WireOpsCache,
  WirePerformanceDashboard,
  WireRulebookLimits,
  WireSettings,
  WireWeeklyDigest,
} from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { useOverviewMeta } from '../../app/shellData';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { Panel } from '../../kit/Panel';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { pageState } from '../../kit/pageState';
import { PageSkeleton } from '../../kit/Skeleton';
import { ErrorState, LoadingState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { Vital } from '../../kit/Vital';
import { needsRowWords } from '../issues/board';
import type { RestoreJob } from '../backups/types';
import { BackupsSection, LastStartSection, PregenSection, StorageSection, ThisWeekSection } from './OverviewCards';
import { dismissRecord, setupReminder } from './setupReminder';
import { limitsFromRoute, overviewView } from './view';
import './overview.css';

export default function OverviewPage() {
  const { session } = useSession();
  const metaQ = useOverviewMeta();
  const liveQ = useQuery({
    queryKey: KEYS.live,
    queryFn: () => getJson<WireLive>('/api/live'),
    refetchInterval: POLL.live,
  });
  const opsQ = useQuery({
    queryKey: KEYS.opsCache,
    queryFn: () => getJson<WireOpsCache>('/api/ops-cache'),
    refetchInterval: POLL.page,
  });
  // The newest test restore. A failed read just leaves the card without a test restore line.
  const restoreQ = useQuery({
    queryKey: KEYS.backupsRestoreStatus,
    queryFn: () => getJson<WireBackupsTestRestoreStatus>('/api/backups/test-restore/status'),
    refetchInterval: POLL.page,
    retry: false,
  });
  const acksQ = useQuery({
    queryKey: KEYS.issuesAcks,
    queryFn: () => getJson<WireIssuesAcks>('/api/issues/acks'),
    refetchInterval: POLL.page,
  });
  const digestQ = useQuery({
    queryKey: KEYS.weeklyDigest,
    queryFn: () => getJson<WireWeeklyDigest>('/api/weekly-digest'),
    refetchInterval: POLL.slow,
  });
  const perfQ = useQuery({
    queryKey: KEYS.performanceDashboard('7d'),
    queryFn: () => getJson<WirePerformanceDashboard>('/api/performance/dashboard', { window: '7d' }),
    refetchInterval: POLL.slow,
    retry: false,
  });
  const qc = useQueryClient();
  const isOwner = session?.role === 'owner';
  const wizardQ = useQuery({ queryKey: KEYS.onboardingWizard, queryFn: () => getJson<WireOnboardingWizard>('/api/onboarding/wizard'), enabled: isOwner, retry: false, refetchOnWindowFocus: false });
  const settingsQ = useQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), enabled: isOwner, retry: false });
  const reminder = setupReminder(wizardQ.data?.state, settingsQ.data, session);
  const [dismiss, setDismiss] = useState<{ busy: boolean; failed: boolean }>({ busy: false, failed: false });
  const dismissReminder = async () => {
    if (dismiss.busy) return;
    setDismiss({ busy: true, failed: false });
    try {
      const next = dismissRecord(await getJson<WireOnboardingWizard>('/api/onboarding/wizard'));
      if (!next) {
        setDismiss({ busy: false, failed: false });
        return;
      }
      await postJson('/api/onboarding/wizard', { state: next });
      await afterSetupWrite(qc);
      setDismiss({ busy: false, failed: false });
    } catch {
      setDismiss({ busy: false, failed: true });
    }
  };
  const limitsQ = useQuery({
    queryKey: KEYS.rulebookLimits,
    queryFn: () => getJson<WireRulebookLimits>('/api/rulebook/limits'),
    refetchInterval: POLL.slow,
    retry: false,
  });

  useEffect(() => {
    document.title = 'Overview, WatchTower';
  }, []);

  const limits = useMemo(
    () => (limitsQ.data ? limitsFromRoute(limitsQ.data) : undefined),
    [limitsQ.data],
  );

  const now = new Date();
  const view = useMemo(
    () =>
      overviewView(
        {
          meta: metaQ.data,
          live: liveQ.data,
          ops: opsQ.data,
          digest: digestQ.data,
          acks: acksQ.data,
          limits,
          perf: perfQ.data,
          restore: restoreQ.data?.job as RestoreJob | undefined,
          hostname: session?.hostname,
        },
        now,
        session?.ui_timezone,
      ),
    [metaQ.data, liveQ.data, opsQ.data, digestQ.data, acksQ.data, limits, perfQ.data, restoreQ.data, session?.hostname, session?.ui_timezone],
  );

  const { plate, vitals, needs, cards, drivers, serverName } = view;
  const gate = pageState({ pending: metaQ.isPending, failed: metaQ.isError, hasData: Boolean(metaQ.data) });
  if (gate === 'loading' || gate === 'error') {
    return (
      <div className="page">
        <header className="t-head">
          <h1 className="t-title">Overview</h1>
        </header>
        {gate === 'error' ? (
          <ErrorPanel
            page="overview"
            error={metaQ.error}
            onRetry={() => {
              void metaQ.refetch();
              void opsQ.refetch();
            }}
          />
        ) : (
          <PageSkeleton page="overview" />
        )}
      </div>
    );
  }
  const liveHref = hrefFor('live');
  const hasAnyCard = Boolean(cards.storage || cards.pregen || cards.backups || cards.lastStart || cards.thisWeek);

  return (
    <div className="page">
      <header className="t-head">
        <h1 className="t-title">Overview</h1>
      </header>

      {reminder.show ? (
        <p className="ov-setup-note" role="note">
          <span>Setup still has things left:</span>
          {reminder.items.map((i) => <Link key={i.href} href={i.href} className="ov-driver-link">{i.label}</Link>)}
          <Button kind="ghost" small disabled={dismiss.busy} aria-label="Dismiss the setup reminder" onClick={() => void dismissReminder()}>Dismiss</Button>
          {dismiss.failed ? <span role="alert">Could not save that. Try again.</span> : null}
        </p>
      ) : null}

      <div className="ov-duo">
        <section aria-labelledby="ov-now-h" className="ov-plate-wrap">
          <h2 id="ov-now-h" className="sr-only">Right now</h2>
          <Panel
            flush
            title={(
              <span className="ov-plate-title">
                <Tag tone={plate.tone}>{plate.word}</Tag>
                <span>Right now</span>
              </span>
            )}
            note={`${serverName}${plate.uptime ? `, up ${plate.uptime}` : ''}`}
          >
            <div className="ov-plate-body">
                <>
                  <p className="t-answer">{plate.headline}</p>
                  {plate.detail ? <p className="t-sub">{plate.detail}</p> : null}

                  {drivers.length > 0 ? (
                    <ul className="ov-drivers" aria-label="Status drivers">
                      {drivers.map((d) => (
                        <li key={d.id} className="ov-driver">
                          {d.href ? (
                            <Link href={d.href} className="ov-driver-link">{d.message}</Link>
                          ) : (
                            <span>{d.message}</span>
                          )}
                          {d.detail ? <span className="ov-driver-detail">{d.detail}</span> : null}
                        </li>
                      ))}
                    </ul>
                  ) : null}

                  {(plate.showFix && plate.fixHref) || plate.restart ? (
                    <div className="ov-plate-actions">
                      {plate.showFix && plate.fixHref ? (
                        <Link href={plate.fixHref} className="k-btn k-btn-primary">
                          Show me the fix
                        </Link>
                      ) : null}
                      {plate.restart ? (
                        <div className="ov-restart">
                          {plate.restart.line ? (
                            <p role="note" aria-label="Restart advice" className="ov-restart-line">
                              {plate.restart.line}
                            </p>
                          ) : null}
                          {(plate.restart.reasons.length > 0 || plate.restart.advice.length > 0) ? (
                            <Disclosure summary="Restart details">
                              {plate.restart.reasons.length > 0 ? (
                                <ul className="ov-plain-list">
                                  {plate.restart.reasons.map((r) => <li key={r}>{r}</li>)}
                                </ul>
                              ) : null}
                              {plate.restart.advice.length > 0 ? (
                                <ul className="ov-plain-list">
                                  {plate.restart.advice.map((a) => <li key={a}>{a}</li>)}
                                </ul>
                              ) : null}
                            </Disclosure>
                          ) : null}
                        </div>
                      ) : null}
                    </div>
                  ) : null}
                </>

              <div className="ov-vitals" role="group" aria-label="Live vitals">
                {vitals.map((v) => (
                  <Vital
                    key={v.key}
                    label={v.label}
                    kind={v.kind}
                    value={v.value}
                    note={v.note || undefined}
                    tone={v.tone}
                    href={liveHref}
                  />
                ))}
              </div>
            </div>
          </Panel>
        </section>

        <section aria-labelledby="ov-needs-h" className="ov-needs-wrap">
          <div className="ov-sec-head">
            <h2 id="ov-needs-h" className="t-section">
              Needs you {needs.total > 0 ? <span className="ov-sec-count">({needs.total})</span> : null}
            </h2>
            <Link href={hrefFor('issues')} className="ov-sec-link">
              All issues
            </Link>
          </div>

          <Panel flush>
            {opsQ.isError ? (
              <ErrorState error={opsQ.error} />
            ) : opsQ.isPending && !opsQ.data ? (
              <LoadingState what="open issues" />
            ) : needs.cards.length > 0 ? (
              <ol className="ov-needs-list">
                {needs.cards.map((c) => {
                  const words = needsRowWords(c, now.getTime(), session?.ui_timezone);
                  return (
                  <li key={c.key} className="ov-need-item">
                    <Link
                      href={hrefFor('issues', { view: 'active', issue: c.key })}
                      className="ov-need-link"
                    >
                      <Tag tone={c.severity === 'critical' ? 'serious' : 'needs'}>{words.tag}</Tag>
                      <span className="ov-need-main">
                        <span className="ov-need-title">{c.title}</span>
                        {c.cause ? <span className="ov-need-cause">{c.cause}</span> : null}
                      </span>
                      <span className="ov-need-when">{words.when}</span>
                    </Link>
                  </li>
                  );
                })}
              </ol>
            ) : (
              <div className="ov-empty-needs">
                <p className="ov-empty-title">Nothing to fix.</p>
                <p className="ov-empty-sub">
                  WatchTower keeps reading the log, crashes, mods and disk, and anything new lands here within a minute.
                </p>
              </div>
            )}
          </Panel>
        </section>
      </div>

      {hasAnyCard ? (
        <section aria-labelledby="ov-rest-h" className="ov-rest-wrap">
          <h2 id="ov-rest-h" className="sr-only">Everything else</h2>
          <div className="ov-cards">
            {cards.storage ? <StorageSection card={cards.storage} /> : null}
            {cards.lastStart ? <LastStartSection card={cards.lastStart} /> : null}
            {cards.backups ? <BackupsSection card={cards.backups} /> : null}
            {cards.pregen ? <PregenSection card={cards.pregen} /> : null}
            {cards.thisWeek ? <ThisWeekSection card={cards.thisWeek} /> : null}
          </div>
        </section>
      ) : null}

      <p className="ov-footer-note">
        WatchTower only advises. It never restarts the server or changes world files.
      </p>
    </div>
  );
}
