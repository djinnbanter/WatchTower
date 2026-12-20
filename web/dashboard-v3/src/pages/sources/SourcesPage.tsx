import { useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireDataSources, WireHealthJobs, WireOpsCache, WireOverviewMeta, WireRulebook, WireRulebookRules, WireSettings } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { ConfirmDialog } from '../../kit/ConfirmDialog';
import { ErrorState, LoadingState } from '../../kit/States';
import { Table, type Column } from '../../kit/Table';
import { Tag, type Tone } from '../../kit/Tag';
import type { JobRow, RowState, SourceRow } from './types';
import { buildSources, wantsHealthJobs } from './view';
import './sources.css';

const STATE_TONE: Record<RowState, Tone> = { on_time: 'good', late: 'needs', idle: 'neutral', ready: 'neutral' };
const JOB_TONE: Record<JobRow['state'], Tone> = { running: 'good', waiting: 'neutral', stopped: 'neutral', failed: 'serious' };
const JOB_WORD: Record<JobRow['state'], string> = { running: 'Running', waiting: 'Waiting', stopped: 'Stopped', failed: 'Failed' };

const INTRO = 'What WatchTower reads to build the other pages, how often, and when it last did. Nothing here changes the server.';

function JobCard({ r, onInfo }: { r: SourceRow; onInfo: (r: SourceRow) => void }) {
  const tag = STATE_TONE[r.state];
  return (
    <li className={`sr-card${r.state === 'late' ? ' sr-card-late' : ''}`}>
      <div className="sr-card-head">
        <div className="sr-card-id">
          <h4 className="sr-card-name">{r.name}</h4>
          <p className="sr-card-reads">{r.reads}</p>
        </div>
        <Tag tone={tag}>{r.stateLabel}</Tag>
      </div>
      <dl className="sr-facts">
        <div><dt>How often</dt><dd>{r.howOften}</dd></div>
        <div><dt>Last ran</dt><dd className="sr-ink">{r.lastRan}</dd></div>
        <div><dt>Next</dt><dd className="sr-mute">{r.next ?? 'Not known'}</dd></div>
      </dl>
      {r.lateNote ? <p className="sr-late">{r.lateNote}</p> : null}
      <button type="button" className="sr-quiet" aria-haspopup="dialog" aria-label={`How this is collected: ${r.name}`} onClick={() => onInfo(r)}>
        How this is collected
      </button>
    </li>
  );
}

function InfoBody({ r }: { r: SourceRow }) {
  const facts: [string, string][] = [
    ['How often', r.howOften],
    ['Last ran', r.lastRan],
    ['Next', r.next ?? 'Not known'],
    ['What it does', r.info.does],
    ['Feeds', r.info.feeds],
    ['Reads from', r.reads],
    ['Setting', r.info.setting],
  ];
  return (
    <>
      <p className="sr-info-state"><Tag tone={STATE_TONE[r.state]}>{r.stateLabel}</Tag></p>
      {r.lateNote ? <p className="sr-info-warn">{r.lateNote}</p> : null}
      <dl className="sr-info">
        {facts.map(([k, v]) => (
          <div key={k}><dt>{k}</dt><dd>{v}</dd></div>
        ))}
      </dl>
    </>
  );
}

const JOB_COLUMNS: Column<JobRow>[] = [
  {
    key: 'name',
    header: 'Job',
    render: (r) => (
      <>
        <span className="sr-name">{r.label}</span>
        {r.line ? <span className="sr-late">{r.line}</span> : null}
      </>
    ),
  },
  { key: 'group', header: 'Kind', render: (r) => r.group },
  { key: 'last', header: 'Last ok', render: (r) => r.lastOk },
  { key: 'state', header: 'State', render: (r) => <Tag tone={JOB_TONE[r.state]}>{JOB_WORD[r.state]}</Tag> },
];

/** The board's fold chevron: 14 px, turns a quarter when the fold opens (sources.css). */
function Chev() {
  return (
    <svg className="sr-chev" aria-hidden="true" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
      <path d="M6 3l5 5-5 5" />
    </svg>
  );
}

export default function SourcesPage() {
  const { session } = useSession();
  const owner = wantsHealthJobs(session?.role);
  const [now, setNow] = useState(() => Date.now());
  const [info, setInfo] = useState<SourceRow | null>(null);

  useEffect(() => {
    document.title = 'Sources, WatchTower';
    const t = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(t);
  }, []);

  const dsQ = useQuery({ queryKey: KEYS.dataSources, queryFn: () => getJson<WireDataSources>('/api/data-sources'), refetchInterval: POLL.live, retry: false });
  const metaQ = useQuery({ queryKey: KEYS.overviewMeta, queryFn: () => getJson<WireOverviewMeta>('/api/overview/meta'), refetchInterval: POLL.live, retry: false });
  const opsQ = useQuery({ queryKey: KEYS.opsCache, queryFn: () => getJson<WireOpsCache>('/api/ops-cache'), refetchInterval: POLL.page, retry: false });
  const settingsQ = useQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), retry: false });
  const rulebookQ = useQuery({ queryKey: KEYS.rulebook, queryFn: () => getJson<WireRulebook>('/api/rulebook'), retry: false });
  const rulesQ = useQuery({ queryKey: KEYS.rulebookRules, queryFn: () => getJson<WireRulebookRules>('/api/rulebook/rules'), retry: false });
  // Only the owner may read this route (HealthRoutes.java:48), so nobody else asks for it.
  const jobsQ = useQuery({ queryKey: KEYS.healthJobs, queryFn: () => getJson<WireHealthJobs>('/api/health/jobs'), enabled: owner, refetchInterval: POLL.page, retry: false });

  const view = useMemo(
    () =>
      buildSources({
        dataSources: dsQ.data,
        meta: metaQ.data,
        ops: opsQ.data,
        settings: settingsQ.data,
        jobs: owner ? jobsQ.data : undefined,
        rules: rulesQ.data,
        rulebook: rulebookQ.data,
        now,
        zone: session?.ui_timezone,
      }),
    [dsQ.data, metaQ.data, opsQ.data, settingsQ.data, jobsQ.data, rulesQ.data, rulebookQ.data, owner, now, session?.ui_timezone],
  );

  const loading = dsQ.isPending && metaQ.isPending && !dsQ.data && !metaQ.data;
  const failed = dsQ.isError && metaQ.isError && !dsQ.data && !metaQ.data;
  const rb = view.rulebook;
  // The card keeps showing the live row, so its times move while the dialog is open.
  const shown = info ? view.groups.flatMap((g) => g.rows).find((r) => r.id === info.id) ?? info : null;

  return (
    <div className="page sr-wrap">
      <header>
        <h1 className="t-title">Sources</h1>
        {loading || failed ? <p className="sr-lead">{INTRO}</p> : <p className="sr-lead" aria-live="polite">{view.lead} {INTRO}</p>}
      </header>

      {loading ? <LoadingState what="sources" /> : null}
      {failed ? <ErrorState error={dsQ.error} action={<Button kind="ghost" small onClick={() => { void dsQ.refetch(); void metaQ.refetch(); }}>Try again</Button>} /> : null}

      {!loading && !failed ? (
        <>
          <div>
            <div className="sr-sechead"><h2 id="sr-jobs" className="t-section">Background jobs</h2></div>
            <section className="k-panel" aria-labelledby="sr-jobs">
              <p className="sr-jobs-line">{view.jobsLine}</p>
              <div className="sr-jobs-body">
                {view.groups.map((g, i) => (
                  <div key={g.id}>
                    <h3 className={`sr-group${i === 0 ? ' sr-group-first' : ''}`}>{g.title} <span className="sr-count">{g.rows.length}</span></h3>
                    <ul className="sr-cards">
                      {g.rows.map((r) => <JobCard key={r.id} r={r} onInfo={setInfo} />)}
                    </ul>
                  </div>
                ))}
              </div>
              {owner && view.ownerDetail ? (
                <details className="sr-fold sr-fold-next">
                  <summary className="sr-sum">
                    <Chev />
                    <span className="sr-sum-title">Technical job list</span>
                    <span className="sr-sum-line">{view.jobs.summary || `${view.jobs.rows.length} internal jobs.`}</span>
                  </summary>
                  <div className="sr-fold-body">
                    <Table caption="Technical job list" columns={JOB_COLUMNS} rows={view.jobs.rows} rowKey={(r) => r.name} />
                  </div>
                </details>
              ) : null}
            </section>
            <p className="sr-foot">
              Settings in capitals live in <span className="sr-mono">watchtower.conf</span>. The report schedule and the scan times can also be changed in{' '}
              <Link href={hrefFor('settings', { panel: 'monitoring' })} className="sr-link">Settings, Monitoring</Link>.
            </p>
          </div>

          <div>
            <div className="sr-sechead"><h2 id="sr-rb" className="t-section">Rulebook</h2></div>
            <section className="k-panel" aria-labelledby="sr-rb">
              {rb.totalCount > 0 ? (
                <>
                  <div className="sr-rb-head">
                    <p className="t-answer sr-rb-answer">{rb.headline}</p>
                    <p className="sr-rb-line">{rb.version ? `Version ${rb.version}. ` : ''}{rb.stateLine}{rb.sourceLine ? ` ${rb.sourceLine}` : ''}</p>
                  </div>
                  {rb.sources.map((s) => (
                    <details key={s.id} className="sr-fold sr-fold-next">
                      <summary className="sr-sum">
                        <Chev />
                        <span className="sr-sum-grid">
                        <span className="sr-src-id">
                          <span className="sr-src-title">{s.title}</span>
                          <span className="sr-src-where">{s.where}</span>
                        </span>
                        <span className="sr-src-ver">{s.version}</span>
                        <span className="sr-src-n">{s.rules} {s.rules === 1 ? 'rule' : 'rules'}</span>
                        <span>{s.flagged ? <Tag tone="needs">{s.messages.length === 1 ? '1 notice' : `${s.messages.length} notices`}</Tag> : null}</span>
                        </span>
                      </summary>
                      <div className="sr-fold-body">
                        <p className="sr-src-blurb">{s.blurb}</p>
                        {s.messages.length > 0 ? (
                          <ul className="sr-notes" aria-label={`Notices for ${s.title}`}>
                            {s.messages.map((m) => <li key={m}>{m}</li>)}
                          </ul>
                        ) : null}
                      </div>
                    </details>
                  ))}
                  <p className="sr-rb-foot">
                    Turn single alerts on or off in{' '}
                    <Link href={hrefFor('settings', { panel: 'alerts' })} className="sr-link">Settings</Link>.
                  </p>
                </>
              ) : (
                <p className="sr-rb-empty">The rulebook has not reported yet.</p>
              )}
            </section>
          </div>
        </>
      ) : null}

      <ConfirmDialog open={shown !== null} title={shown?.name ?? ''} confirmLabel="Close" hideCancel onConfirm={() => setInfo(null)} onCancel={() => setInfo(null)}>
        {shown ? <InfoBody r={shown} /> : null}
      </ConfirmDialog>
    </div>
  );
}
