import { useEffect, useMemo, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJson, postJson } from '../../api/client';
import { afterBackupWrite, KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireBackupsSources, WireBackupsTestRestoreStatus, WireOpsCache, WireOverviewMeta, WireRulebookLimits, WireSettings } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { ConfirmDialog } from '../../kit/ConfirmDialog';
import { Meter } from '../../kit/Meter';
import { Panel } from '../../kit/Panel';
import { EmptyState, ErrorState, LoadingState } from '../../kit/States';
import { Tag, type Tone } from '../../kit/Tag';
import {
  backupErrorText,
  backupRows,
  backupWriteGate,
  buildBackups,
  checkLabel,
  cloudRow,
  dirsWithNew,
  findingText,
  needsVerifyWarning,
  trackedDirs,
  verifyPollDelay,
  verifyWarnThreshold,
} from './view';
import FolderBrowser from './FolderBrowser';
import { CloudStatus } from './CloudStatus';
import { CLOUD } from './cloudCopy';
import type { BackupRow, RestoreJob } from './types';
import './backups.css';

const STATUS_TONE: Record<string, Tone> = { healthy: 'good', late: 'needs', cant_open: 'serious', none: 'neutral' };

export default function BackupsPage() {
  const { session } = useSession();
  const qc = useQueryClient();
  const gate = backupWriteGate(session ?? undefined);
  const zone = session?.ui_timezone;
  const [weekOffset, setWeekOffset] = useState(0);
  const [pickedPath, setPickedPath] = useState<string | null>(null);
  const [notice, setNotice] = useState<{ kind: 'unavailable' | 'error' | 'info'; text: string } | null>(null);
  const [warnPath, setWarnPath] = useState<string | null>(null);
  const [browsing, setBrowsing] = useState(false);
  const checkingSince = useRef<number | null>(null);

  useEffect(() => {
    document.title = 'Backups, WatchTower';
  }, []);

  const opsQ = useQuery({
    queryKey: KEYS.opsCache,
    queryFn: () => getJson<WireOpsCache>('/api/ops-cache'),
    // A queued check reads "Checking now"; look again soon so the answer lands without a click.
    refetchInterval: (q) => {
      const anyChecking = backupRows(q.state.data, Date.now()).some((r) => r.verify === 'pending');
      if (!anyChecking) {
        checkingSince.current = null;
        return POLL.page;
      }
      checkingSince.current ??= Date.now();
      return verifyPollDelay(Date.now() - checkingSince.current);
    },
    retry: false,
  });
  const settingsQ = useQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), retry: false });
  const metaQ = useQuery({ queryKey: KEYS.overviewMeta, queryFn: () => getJson<WireOverviewMeta>('/api/overview/meta'), retry: false });
  const limitsQ = useQuery({ queryKey: KEYS.rulebookLimits, queryFn: () => getJson<WireRulebookLimits>('/api/rulebook/limits'), retry: false });
  const restoreQ = useQuery({
    queryKey: KEYS.backupsRestoreStatus,
    queryFn: () => getJson<WireBackupsTestRestoreStatus>('/api/backups/test-restore/status'),
    refetchInterval: (q) => ((q.state.data?.job as RestoreJob | undefined)?.status === 'running' ? POLL.live : false),
    retry: false,
  });

  const isOwner = session?.role === 'owner';
  // Owner only. Any error (a 403 included) leaves the block out.
  const cloudQ = useQuery({
    queryKey: KEYS.backupsSources,
    queryFn: () => getJson<WireBackupsSources>('/api/backups/sources'),
    enabled: isOwner,
    refetchInterval: POLL.page,
    retry: false,
  });
  const cloud = isOwner && !cloudQ.isError ? cloudRow(cloudQ.data, new Date()) : null;

  const view = useMemo(
    () =>
      buildBackups({
        ops: opsQ.data,
        settings: settingsQ.data,
        meta: metaQ.data,
        job: restoreQ.data?.job as RestoreJob | undefined,
        now: Date.now(),
        zone,
        weekOffset,
        pickedPath,
      }),
    [opsQ.data, settingsQ.data, metaQ.data, restoreQ.data, zone, weekOffset, pickedPath],
  );

  const fail = (e: unknown) => setNotice(backupErrorText(e));
  const done = () => void afterBackupWrite(qc);

  const scan = useMutation({
    mutationFn: () => postJson('/api/backups/scan'),
    onSuccess: () => {
      setNotice({ kind: 'info', text: 'Folders scanned.' });
      done();
    },
    onError: fail,
  });
  const check = useMutation({
    mutationFn: (path: string) => postJson('/api/backups/verify', { path }),
    onSuccess: () => {
      setNotice(null);
      done();
      void qc.invalidateQueries({ queryKey: KEYS.issuesPeek });
    },
    onError: fail,
  });
  const restore = useMutation({
    mutationFn: (path: string) => postJson('/api/backups/test-restore', { path }),
    onSuccess: () => {
      setNotice(null);
      done();
    },
    onError: fail,
  });
  const cleanup = useMutation({
    mutationFn: (id: string | null) => postJson('/api/backups/test-restore/cleanup', id ? { id } : {}),
    onSuccess: done,
    onError: fail,
  });
  const addDir = useMutation({
    // The server keeps exactly the list it is sent, so read the settings again right before saving.
    mutationFn: async (path: string) => {
      const fresh = await qc.fetchQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), staleTime: 0 });
      return postJson('/api/backups/dirs', { dirs: dirsWithNew(trackedDirs(fresh), path) });
    },
    onSuccess: () => {
      setBrowsing(false);
      setNotice({ kind: 'info', text: 'Folder added.' });
      done();
    },
    onError: (e) => {
      setBrowsing(false);
      fail(e);
    },
  });

  function startCheck(r: BackupRow) {
    if (needsVerifyWarning(r.fileCount, verifyWarnThreshold(limitsQ.data))) setWarnPath(r.path);
    else check.mutate(r.path);
  }

  const loading = opsQ.isPending && !opsQ.data;
  const picked = view.picked;
  const warnRow = warnPath ? backupRows(opsQ.data, Date.now()).find((r) => r.path === warnPath) : undefined;
  const dirs = trackedDirs(settingsQ.data);
  const age = view.lastBackup?.ageHours ?? null;
  const rs = view.restore;
  const restoring = rs.forPicked && rs.state === 'running';

  return (
    <div className="page bk-wrap">
      <header className="t-head">
        <h1 className="t-title">Backups</h1>
        <Button kind="ghost" small onClick={() => scan.mutate()} disabled={gate.disabled || scan.isPending} title={gate.title}>
          {scan.isPending ? 'Scanning' : 'Scan folders'}
        </Button>
      </header>

      <div className="bk-notice" aria-live="polite">
        {notice ? <p className={`bk-toast bk-notice-${notice.kind}`}>{notice.text}</p> : null}
      </div>

      {loading ? <LoadingState what="backups" /> : null}
      {opsQ.isError && !opsQ.data ? (
        <ErrorState error={opsQ.error} action={<Button kind="ghost" small onClick={() => void opsQ.refetch()}>Try again</Button>} />
      ) : null}

      {!loading && !(opsQ.isError && !opsQ.data) ? (
        <>
          <Panel
            level={2}
            flush
            title={
              <span className="bk-ttl">
                <Tag tone={STATUS_TONE[view.status]}>{view.statusLabel}</Tag>
                <span>Latest backup</span>
              </span>
            }
          >
            <div className="bk-answer">
              <p className="t-answer bk-hero">{view.headline}</p>
              {view.lastBackup && age !== null ? (
                <div className="bk-age">
                  <Meter
                    bare
                    value={age}
                    max={view.staleHours}
                    label={view.ageLabel}
                    tone={view.status === 'healthy' ? 'neutral' : view.status === 'late' ? 'needs' : 'serious'}
                    axis={view.axis.map((text) => ({ text, emphasis: text.startsWith('now ') }))}
                  />
                </div>
              ) : null}
              <p className="bk-hero-detail">{view.headlineDetail}</p>
            </div>
          </Panel>

          <div>
            <div className="bk-sec-head">
              <h2 id="bk-week" className="t-section">{view.weekLabel}</h2>
              <div className="bk-week-nav">
                {!view.canGoLater ? <span className="bk-muted">This is the current week</span> : null}
                <Button kind="ghost" small onClick={() => setWeekOffset((n) => n + 1)} aria-label="Earlier week">Earlier</Button>
                <Button kind="ghost" small onClick={() => setWeekOffset((n) => Math.max(0, n - 1))} disabled={!view.canGoLater} aria-label="Later week">Later</Button>
              </div>
            </div>
            <section className="k-panel" aria-labelledby="bk-week">
              <ol className="bk-days" aria-label="Backups by day">
                {view.weekDays.map((d) => (
                  <li key={d.key} className="bk-day">
                    <span className={`bk-day-head${d.today ? ' bk-day-today' : ''}`}>{d.head}{d.today ? ', today' : ''}</span>
                    {d.path ? (
                      <button
                        type="button"
                        className="bk-day-btn"
                        aria-pressed={picked?.path === d.path}
                        aria-label={`${d.head}, ${d.size}, ${d.word.toLowerCase()}`}
                        onClick={() => setPickedPath(d.path)}
                      >
                        <span className="bk-mono-s">{d.time}</span>
                        <span className="bk-day-size">{d.size}</span>
                        <span className="bk-mono-s">{d.delta}</span>
                        <span className={`bk-day-word bk-tone-${d.tone}`}>{d.word}</span>
                      </button>
                    ) : (
                      <span className={`bk-day-empty bk-tone-${d.tone}`}>{d.word}</span>
                    )}
                  </li>
                ))}
              </ol>
            </section>
          </div>

          <div>
            <div className="bk-sec-head">
              <h2 id="bk-all" className="t-section">
                {picked ? `${view.pickedMade} backup` : 'No backup picked'}
                {picked ? <span className="bk-file"> {picked.file}</span> : null}
              </h2>
            </div>
            <section className="k-panel" aria-labelledby="bk-all">
              {picked ? (
                <div className="bk-picked">
                  <div className="bk-verdict">
                    <h3>{view.pickedVerdict}</h3>
                    <Tag tone={view.pickedTag.tone}>{view.pickedTag.text}</Tag>
                  </div>
                  <ol className="bk-steps" aria-label="What WatchTower knows about this backup">
                    <li className="bk-card bk-card-on">
                      <p className="bk-step-name"><span className="bk-mark bk-mark-on" aria-hidden="true">✓</span>Made</p>
                      <p className="bk-line">{view.pickedMade}</p>
                      <p className="bk-body">{view.weekDays.find((d) => d.path === picked.path)?.size ?? ''} {view.pickedDelta}.</p>
                      <p className="bk-mono-m">{view.pickedFolder}</p>
                    </li>
                    <li className={`bk-card${view.pickedSteps.checked ? ' bk-card-on' : ''}`}>
                      <p className="bk-step-name">
                        <span className={`bk-mark${view.pickedSteps.checked ? ' bk-mark-on' : ''}`} aria-hidden="true">{view.pickedSteps.checked ? '✓' : picked.verify === 'broken' ? '!' : '2'}</span>
                        Checked
                      </p>
                      <p className={`bk-line${view.pickedSteps.checked ? '' : ' bk-off'}`}>{view.checkState}</p>
                      <p className="bk-body">Lists every file in the archive. About a minute. Nothing is unpacked.</p>
                      {picked.findings.length > 0 && picked.verify !== 'pending' ? (
                        <ul className="bk-findings">
                          {picked.findings.map((f) => <li key={f}>{findingText(f)}</li>)}
                        </ul>
                      ) : null}
                      <div className="bk-actions">
                        <Button kind="ghost" small onClick={() => startCheck(picked)} disabled={gate.disabled || picked.verify === 'pending' || check.isPending} title={gate.title}>
                          {picked.verify === 'pending' || check.isPending ? 'Checking now' : picked.verify === 'none' ? 'Check this backup' : 'Check it again'}
                        </Button>
                      </div>
                    </li>
                    <li className={`bk-card${view.pickedSteps.restored ? ' bk-card-on' : ''}`}>
                      <p className="bk-step-name">
                        <span className={`bk-mark${view.pickedSteps.restored ? ' bk-mark-on' : ''}`} aria-hidden="true">{view.pickedSteps.restored ? '✓' : '3'}</span>
                        Test restored <Tag tone="alpha">Alpha</Tag>
                      </p>
                      <p className={`bk-line${view.pickedSteps.restored ? '' : ' bk-off'}`}>{view.restoreState}</p>
                      <p className="bk-body">Unpacks a copy into <code className="bk-code">watchtower/sandbox/</code> to prove it restores. Your live world is not touched.</p>
                      {rs.forPicked && rs.state !== 'idle' ? (
                        <p aria-live="polite" className={rs.state === 'error' ? 'bk-step-text bk-notice-error' : 'bk-step-text'}>
                          {rs.text}
                          {rs.state === 'running' && rs.pct !== null ? ` ${Math.round(rs.pct)}%` : ''}
                        </p>
                      ) : null}
                      {restoring && rs.pct !== null ? <Meter thin bare value={rs.pct} max={100} label={`Test restore ${Math.round(rs.pct)} percent`} /> : null}
                      <div className="bk-actions">
                        <Button kind="ghost" small onClick={() => restore.mutate(picked.path)} disabled={gate.disabled || !view.canTestRestore || restore.isPending} title={gate.title}>
                          {view.pickedSteps.restored ? 'Test restore again' : 'Test restore this backup'}
                        </Button>
                        {rs.state === 'ok' || rs.state === 'error' ? (
                          <Button kind="ghost" small onClick={() => cleanup.mutate(rs.id)} disabled={gate.disabled || cleanup.isPending} title={gate.title}>
                            Clean up the sandbox
                          </Button>
                        ) : null}
                      </div>
                    </li>
                  </ol>
                </div>
              ) : (
                <EmptyState title="Pick a backup in the week above to see it here.">
                  {view.lastBackup ? 'Use Earlier to reach older weeks.' : 'WatchTower has not found a backup in the folders it watches.'}
                </EmptyState>
              )}
              <p className="bk-count">{view.countLine}</p>
            </section>
          </div>

          <div>
            <div className="bk-sec-head">
              <h2 id="bk-disk" className="t-section">Disk and settings</h2>
            </div>
            <section className="k-panel bk-disk" aria-labelledby="bk-disk">
              <dl className="bk-facts">
                {view.stats.map((t) => (
                  <div key={t.label} className="bk-fact">
                    <dt>{t.label}</dt>
                    <dd className={t.muted ? 'bk-fact-off' : undefined}>
                      <span className="bk-fact-v">{t.value}</span>
                      {t.unit ? <span className="bk-fact-u">{t.unit}</span> : null}
                    </dd>
                  </div>
                ))}
              </dl>
              {cloud ? (
                <section className="bk-block" aria-labelledby="bk-cloud-h">
                  <h3 id="bk-cloud-h" className="bk-step-name">{CLOUD.title}</h3>
                  <CloudStatus row={cloud} />
                </section>
              ) : null}
              <div className="bk-block">
                <p className="bk-step-name">Folders WatchTower watches</p>
                {dirs.length === 0 ? <p className="bk-muted">None set yet.</p> : <ul className="bk-dirs">{dirs.map((d) => <li key={d} className="bk-path">{d}</li>)}</ul>}
                <Button kind="ghost" small onClick={() => setBrowsing(true)} disabled={gate.disabled || addDir.isPending || !settingsQ.isSuccess} title={gate.title}>
                  Add folder
                </Button>
              </div>
              <div className="bk-block bk-disk-foot">
                <span className="bk-muted">{view.externalNote}</span>
                <Link href={hrefFor('settings', { panel: 'backups' })} className="bk-link">Change these in Settings</Link>
              </div>
            </section>
          </div>

          <p className="bk-muted">WatchTower watches the backup folder. Your host or backup tool makes the backups, and WatchTower never deletes them.</p>
        </>
      ) : null}

      <ConfirmDialog
        open={warnPath !== null}
        title="Check this backup?"
        confirmLabel="Check now"
        busy={check.isPending}
        onConfirm={() => {
          if (warnPath) check.mutate(warnPath, { onSettled: () => setWarnPath(null) });
        }}
        onCancel={() => setWarnPath(null)}
      >
        This backup has about {warnRow?.fileCount?.toLocaleString('en-US') ?? 'a very large number of'} files. Checking it can take a few minutes and keeps the disk busy. Check now?
      </ConfirmDialog>
      <FolderBrowser open={browsing} busy={addDir.isPending} onPick={(p) => addDir.mutate(p)} onClose={() => setBrowsing(false)} />
    </div>
  );
}
