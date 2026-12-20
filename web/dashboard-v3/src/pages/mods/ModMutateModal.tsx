import { useEffect, useMemo, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJobJson, postJson } from '../../api/client';
import { afterModWrite } from '../../api/keys';
import { hrefFor } from '../../app/pages';
import { Button } from '../../kit/Button';
import { ConfirmDialog } from '../../kit/ConfirmDialog';
import { Tag, type Tone } from '../../kit/Tag';
import type {
  ModDisableResult,
  ModMutateJob,
  ModMutateKind,
  ModMutateStartResponse,
} from './modsTypes';
import {
  modMutationError,
  parseWorldRiskError,
  undoAllowed,
  type ModCapabilities,
  type UpdateBand,
} from './view';
import { ModIcon } from './ModIcon';
import {
  beforeYouGo,
  cancelLabel,
  groupMutateRows,
  kindNote,
  mutateRows,
  mutateTitle,
  progressLine,
  reopenFailure,
  requirementsRefusalView,
  restartLine,
  resultRows,
  resultSummary,
  stepViews,
  type ModMutateItem,
  type ModMutateRequest,
  type MutateResultRow,
  type MutateRowView,
  type StepView,
} from './mutateView';
import './mods-detail.css';
import './mods-updates.css';

export type { ModMutateItem, ModMutateRequest };

export type ModMutateModalProps = {
  request: ModMutateRequest | null;
  caps: ModCapabilities;
  liveServer: boolean;
  onClose: () => void;
  onCompleted: (summary: string) => void;
  /** Asks the page to open an undo for one mod. Shown on the result screen. */
  onRequestUndo?: (request: ModMutateRequest) => void;
  /** Reopen a finished job read-only. The request only names the mods. */
  viewJobId?: string | null;
  /** Called once a run reaches its end, so the page can keep the last result. */
  onFinished?: (done: { request: ModMutateRequest; jobId?: string; ok: boolean; summary: string }) => void;
};

const TERMINAL_STATES = new Set(['done', 'failed', 'cancelled']);
const JOB_POLL_MS = 600;

function doneSummary(req: ModMutateRequest): string {
  const first = req.items[0];
  const n = req.items.length;
  switch (req.kind) {
    case 'swap':
      return `Updated ${first?.label ?? 'mod'}${first?.toVersion ? ` to ${first.toVersion}` : ''}. Restart when ready.`;
    case 'batch':
      return `Updated ${n} ${n === 1 ? 'mod' : 'mods'}. Restart when ready.`;
    case 'disable':
      return `Turned off ${first?.label ?? 'mod'}. Restart when ready.`;
    case 'enable':
      return `Turned on ${first?.label ?? 'mod'}. Restart when ready.`;
    case 'quarantine':
      return `Moved ${first?.label ?? 'mod'} to quarantine. Restart when ready.`;
    case 'undo':
      return `Put the previous jar back for ${first?.label ?? 'mod'}. Restart when ready.`;
  }
}

function isAllowedByCaps(req: ModMutateRequest, caps: ModCapabilities): { ok: boolean; reason?: string } {
  if (req.kind === 'swap' || req.kind === 'batch') {
    return caps.canMutate ? { ok: true } : { ok: false, reason: caps.mutateBlockedTitle };
  }
  if (req.kind === 'enable' || req.kind === 'disable' || req.kind === 'quarantine') {
    return caps.canDisable ? { ok: true } : { ok: false, reason: caps.disableBlockedTitle };
  }
  const backupKind = req.items[0]?.backupKind;
  if (undoAllowed(caps, backupKind)) return { ok: true };
  return {
    ok: false,
    reason: backupKind === 'quarantine' ? caps.disableBlockedTitle ?? caps.mutateBlockedTitle : caps.mutateBlockedTitle,
  };
}

const BAND_TONE: Record<UpdateBand, Tone> = { safe: 'good', caution: 'needs', unknown: 'needs', breaking: 'serious' };
const OUTCOME_TONE: Record<MutateResultRow['outcome'], Tone> = { updated: 'good', skipped: 'needs', failed: 'serious' };

function StepIcon({ state }: { state: StepView['state'] }) {
  const word = { pending: 'Waiting', active: 'In progress', done: 'Done', failed: 'Failed' }[state];
  return (
    <>
      <span aria-hidden="true" className={`md-step-icon md-step-icon-${state}`}>
        {state === 'done' ? '✓' : state === 'failed' ? '✕' : ''}
      </span>
      <span className="sr-only">{word}: </span>
    </>
  );
}

function ModRow({ row, iconUrl }: { row: MutateRowView; iconUrl?: string }) {
  return (
    <li className="md-mrow">
      <ModIcon mod={{ id: row.modId, displayName: row.label, modrinthIconUrl: iconUrl }} size={24} />
      <span className="md-mrow-name">{row.label}</span>
      <span className="md-mrow-end">
        {row.versionPill ? <span className="md-vpill">{row.versionPill}</span> : null}
        {row.band !== 'safe' ? <Tag tone={BAND_TONE[row.band]}>{row.chipLabel}</Tag> : null}
      </span>
      {row.reasonText ? <span className="md-mrow-why">{row.reasonText}</span> : null}
    </li>
  );
}

export function ModMutateModal({
  request,
  caps,
  liveServer,
  onClose,
  onCompleted,
  onRequestUndo,
  viewJobId = null,
  onFinished,
}: ModMutateModalProps) {
  const qc = useQueryClient();

  const [activeRequest, setActiveRequest] = useState<ModMutateRequest | null>(request);
  const [phase, setPhase] = useState<'confirm' | 'running' | 'done' | 'failed'>('confirm');
  const [worldRiskGate, setWorldRiskGate] = useState(false);
  const [worldRiskReasons, setWorldRiskReasons] = useState<string[]>([]);
  const [confirmWorldRisk, setConfirmWorldRisk] = useState(false);
  const [jobId, setJobId] = useState<string | null>(null);
  const [job, setJob] = useState<ModMutateJob | null>(null);
  const [errState, setErrState] = useState<{
    message: string;
    sourcesHref?: string;
    showSourcesLink?: boolean;
  } | null>(null);

  const [notKept, setNotKept] = useState(false);
  const readOnly = Boolean(viewJobId);
  const onFinishedRef = useRef(onFinished);
  onFinishedRef.current = onFinished;
  const completedRef = useRef(false);
  const lastKeyRef = useRef<string | undefined>(undefined);

  useEffect(() => {
    setActiveRequest(request);
    completedRef.current = false;
    lastKeyRef.current = undefined;
    setPhase(viewJobId ? 'running' : 'confirm');
    setJobId(null);
    setJob(null);
    setErrState(null);
    setNotKept(false);
    if (!request) {
      setWorldRiskGate(false);
      setWorldRiskReasons([]);
      setConfirmWorldRisk(false);
      return;
    }
    const isDisableOrQuarantine = request.kind === 'disable' || request.kind === 'quarantine';
    const highRiskItems = request.items.filter((i) => i.worldRisk?.high);
    const reasons = [...new Set(highRiskItems.flatMap((i) => i.worldRisk?.reasons ?? []))];
    setWorldRiskGate(isDisableOrQuarantine && highRiskItems.length > 0);
    setWorldRiskReasons(reasons);
    setConfirmWorldRisk(false);
  }, [request, viewJobId]);

  useEffect(() => {
    if (!request || !viewJobId) return;
    let active = true;
    getJobJson<ModMutateJob>(viewJobId)
      .then((stored) => {
        if (!active) return;
        setJob(stored);
        setPhase(stored.state === 'done' ? 'done' : 'failed');
        if (stored.state !== 'done') {
          setErrState({ message: stored.error || `The mod change did not finish (${stored.state}).` });
        }
      })
      .catch((err) => {
        if (!active) return;
        const fail = reopenFailure(err);
        if (fail.notKept) setNotKept(true);
        else setErrState({ message: fail.message });
        setPhase('failed');
      });
    return () => {
      active = false;
    };
  }, [request, viewJobId]);

  useEffect(() => {
    if (!activeRequest || phase !== 'running' || !jobId) return;
    let active = true;
    let timer: number | undefined;
    const reqSnap = activeRequest;

    async function pollOnce() {
      if (!active || !jobId) return;
      try {
        const nextJob = await getJobJson<ModMutateJob>(jobId);
        if (!active) return;
        setJob(nextJob);
        if (!TERMINAL_STATES.has(nextJob.state)) lastKeyRef.current = nextJob.state;
        if (TERMINAL_STATES.has(nextJob.state)) {
          onFinishedRef.current?.({
            request: reqSnap,
            jobId,
            ok: nextJob.state === 'done',
            summary: nextJob.state === 'done' ? doneSummary(reqSnap) : nextJob.error || 'The change did not finish.',
          });
          if (nextJob.state === 'done') {
            setPhase('done');
            const modId = reqSnap.items.length === 1 ? reqSnap.items[0]?.modId : undefined;
            await afterModWrite(qc, modId);
            if (!completedRef.current) {
              completedRef.current = true;
              onCompleted(doneSummary(reqSnap));
            }
          } else {
            setPhase('failed');
            setErrState({
              message: nextJob.error || `The mod change did not finish (${nextJob.state}).`,
            });
          }
          return;
        }
        timer = window.setTimeout(() => void pollOnce(), JOB_POLL_MS);
      } catch (err) {
        if (!active) return;
        const mapped = modMutationError(err);
        setPhase('failed');
        setErrState({
          message: mapped.message,
          sourcesHref: mapped.sourcesHref,
          showSourcesLink: mapped.isFeatureDisabled,
        });
      }
    }

    timer = window.setTimeout(() => void pollOnce(), JOB_POLL_MS);
    return () => {
      active = false;
      if (timer !== undefined) window.clearTimeout(timer);
    };
  }, [activeRequest, phase, jobId, qc, onCompleted]);

  const capCheck = useMemo(
    () => (activeRequest ? isAllowedByCaps(activeRequest, caps) : { ok: false }),
    [activeRequest, caps],
  );

  const rows = useMemo(() => (activeRequest ? mutateRows(activeRequest.items) : []), [activeRequest]);
  const groups = useMemo(() => groupMutateRows(rows), [rows]);
  const before = useMemo(
    () =>
      activeRequest
        ? beforeYouGo({ kind: activeRequest.kind, items: activeRequest.items, worldRiskReasons })
        : null,
    [activeRequest, worldRiskReasons],
  );

  if (!activeRequest) {
    return (
      <ConfirmDialog
        open={false}
        title=""
        confirmLabel="Confirm"
        onConfirm={() => undefined}
        onCancel={onClose}
      >
        {null}
      </ConfirmDialog>
    );
  }

  const req = activeRequest;
  const first = req.items[0];
  const isRunning = phase === 'running';
  const isTerminal = phase === 'done' || phase === 'failed';
  const blockedByWorldRisk =
    (req.kind === 'disable' || req.kind === 'quarantine') && worldRiskGate && !confirmWorldRisk;
  const confirmDisabled = !isTerminal && (!capCheck.ok || blockedByWorldRisk);

  async function submitMutation(targetReq: ModMutateRequest = req) {
    if (!isAllowedByCaps(targetReq, caps).ok) return;
    const firstItem = targetReq.items[0];
    setErrState(null);
    setJob(null);
    setJobId(null);
    setPhase('running');

    try {
      if (targetReq.kind === 'disable' || targetReq.kind === 'enable') {
        const endpoint = targetReq.kind === 'disable' ? '/api/mods/disable' : '/api/mods/enable';
        await postJson<ModDisableResult>(endpoint, {
          jar: firstItem?.jar ?? '',
          ...(confirmWorldRisk ? { confirm_world_risk: true } : {}),
        });
        setPhase('done');
        await afterModWrite(qc, firstItem?.modId);
        if (!completedRef.current) {
          completedRef.current = true;
          onCompleted(doneSummary(targetReq));
        }
        return;
      }

      let startRes: ModMutateStartResponse;
      if (targetReq.kind === 'swap') {
        startRes = await postJson<ModMutateStartResponse>('/api/mods/mutate/swap', {
          mod_id: firstItem?.modId ?? '',
          modrinth_version_id: firstItem?.versionId ?? '',
          impact_fingerprint: firstItem?.impactFingerprint ?? '',
          confirm: true,
          ...(firstItem?.jar ? { jar: firstItem.jar } : {}),
          ...(firstItem?.projectId ? { project_id: firstItem.projectId } : {}),
          ...(firstItem?.expectedSha512 ? { expected_sha512: firstItem.expectedSha512 } : {}),
        });
      } else if (targetReq.kind === 'batch') {
        startRes = await postJson<ModMutateStartResponse>('/api/mods/mutate/batch', {
          steps: targetReq.items.map((item) => ({
            mod_id: item.modId,
            modrinth_version_id: item.versionId ?? '',
            ...(item.projectId ? { project_id: item.projectId } : {}),
            ...(item.jar ? { jar: item.jar } : {}),
          })),
          impact_fingerprints: targetReq.items.map((item) => ({
            mod_id: item.modId,
            version_id: item.versionId ?? '',
            fingerprint: item.impactFingerprint ?? '',
          })),
          confirm: true,
          // The page's "Also let me pick updates not marked Safe" box already decided what is in the list.
          allow_non_safe: Boolean(
            targetReq.needsNonSafe || targetReq.allowNonSafeInitial || targetReq.items.some((i) => i.band !== 'safe'),
          ),
          ...(targetReq.continueOnFailure ? { continue_on_failure: true } : {}),
        });
      } else if (targetReq.kind === 'quarantine') {
        startRes = await postJson<ModMutateStartResponse>('/api/mods/mutate/quarantine', {
          mod_id: firstItem?.modId ?? '',
          ...(firstItem?.jar ? { jar: firstItem.jar } : {}),
          confirm: true,
          ...(confirmWorldRisk ? { confirm_world_risk: true } : {}),
        });
      } else {
        startRes = await postJson<ModMutateStartResponse>('/api/mods/mutate/undo', {
          ...(firstItem?.backupId ? { backup_id: firstItem.backupId } : {}),
          mod_id: firstItem?.modId ?? '',
          confirm: true,
        });
      }

      if (startRes.job) setJob(startRes.job);
      if (startRes.job_id) {
        setJobId(startRes.job_id);
      } else {
        setPhase('done');
        const modId = targetReq.items.length === 1 ? targetReq.items[0]?.modId : undefined;
        await afterModWrite(qc, modId);
        if (!completedRef.current) {
          completedRef.current = true;
          onCompleted(doneSummary(targetReq));
        }
      }
    } catch (err) {
      const worldRisk = parseWorldRiskError(err);
      if (worldRisk.isWorldRisk) {
        setPhase('confirm');
        setWorldRiskGate(true);
        if (worldRisk.reasons.length > 0) {
          setWorldRiskReasons((prev) => [...new Set([...prev, ...worldRisk.reasons])]);
        }
        setConfirmWorldRisk(false);
        setErrState({ message: worldRisk.message });
        return;
      }

      const mapped = modMutationError(err);
      setPhase('confirm');
      setErrState({
        message: mapped.message,
        sourcesHref: mapped.sourcesHref,
        showSourcesLink: mapped.isFeatureDisabled,
      });
    }
  }

  function handleDialogConfirm() {
    if (isTerminal) {
      onClose();
      return;
    }
    if (isRunning || confirmDisabled) return;
    void submitMutation(req);
  }

  const refusal = phase === 'failed' && !notKept ? requirementsRefusalView(job) : null;
  const results = isTerminal && !refusal && !notKept ? resultRows(req.kind, req.items, job, phase) : [];
  const allUpdated = results.length > 0 && results.every((r) => r.outcome === 'updated');
  const baseTitle = mutateTitle(req.kind, req.items);
  const dialogTitle = notKept
    ? 'Result not kept'
    : refusal
    ? refusal.title
    : phase === 'done'
      ? allUpdated || results.length === 0
        ? 'Done'
        : 'Finished, with problems'
      : phase === 'failed'
        ? 'The change did not finish'
        : baseTitle;
  const steps = stepViews(req.kind, phase, job?.state, lastKeyRef.current);
  const progress = progressLine(req.kind, phase, job, req.items.length);
  const shownError = refusal
    ? null
    : notKept
      ? null
      : errState ?? (!capCheck.ok && capCheck.reason ? { message: capCheck.reason } : null);

  const undoable = results
    .filter((r) => r.outcome === 'updated')
    .map((r) => {
      const step = job?.steps?.find((s) => s.mod_id === r.modId);
      const backupId = step?.backup_id || (req.items.length === 1 ? job?.backup_id : undefined);
      return backupId && (req.kind === 'swap' || req.kind === 'batch') ? { row: r, backupId } : null;
    })
    .filter((x): x is { row: MutateResultRow; backupId: string } => x !== null);

  return (
    <ConfirmDialog
      open
      title={dialogTitle}
      confirmLabel={isTerminal ? 'Close' : baseTitle}
      destructive={req.kind === 'quarantine' && phase === 'confirm'}
      busy={isRunning}
      busyLabel="Working"
      cancelBusyLabel={cancelLabel(phase)}
      confirmDisabled={confirmDisabled}
      hideCancel={isTerminal}
      className="md-mutate-dialog"
      focusConfirm
      onConfirm={handleDialogConfirm}
      onCancel={onClose}
    >
      <div className="md-mutate-body">
        <p className="md-mutate-lead">
          {notKept ? (
            'WatchTower keeps the result of an update only until the server restarts. This one is gone.'
          ) : refusal ? (
            refusal.lead
          ) : (
            <>
              {phase === 'done' ? 'The files are changed on disk. ' : ''}
              {restartLine(liveServer)}
            </>
          )}
        </p>
        {req.kind !== 'swap' && req.kind !== 'batch' && phase === 'confirm' ? (
          <p className="md-muted">{kindNote(req.kind)}</p>
        ) : null}

        {phase === 'confirm' || isRunning ? (
          <div className="md-mutate-scroll">
            {groups.safe.length > 0 ? (
              <div>
                {groups.other.length > 0 ? <p className="md-mutate-group-head">Safe</p> : null}
                <ul className="md-mutate-list" aria-label="Safe changes">
                  {groups.safe.map((r) => (
                    <ModRow key={r.modId} row={r} iconUrl={req.items.find((i) => i.modId === r.modId)?.iconUrl} />
                  ))}
                </ul>
              </div>
            ) : null}
            {groups.other.length > 0 ? (
              <div>
                <p className="md-mutate-group-head">Not marked Safe</p>
                <ul className="md-mutate-list" aria-label="Changes to check first">
                  {groups.other.map((r) => (
                    <ModRow key={r.modId} row={r} iconUrl={req.items.find((i) => i.modId === r.modId)?.iconUrl} />
                  ))}
                </ul>
              </div>
            ) : null}
          </div>
        ) : null}

        {before && phase === 'confirm' ? (
          <div className={before.worldRisk.length > 0 ? 'md-before md-before-risk' : 'md-before'}>
            <p className="md-before-head">Before you go</p>
            {before.blockers.length > 0 ? (
              <ul>
                {before.blockers.map((b) => (
                  <li key={b}>{b}</li>
                ))}
              </ul>
            ) : null}
            {before.relyOn.length > 0 ? (
              <p className="md-before-line">Other mods rely on this one: {before.relyOn.join(', ')}.</p>
            ) : null}
            {before.worldRisk.length > 0 ? (
              <>
                <label className="md-check-box md-check-box-risk">
                  <input
                    type="checkbox"
                    checked={confirmWorldRisk}
                    onChange={(e) => setConfirmWorldRisk(e.target.checked)}
                  />
                  <span>I understand this mod may affect existing world data if it is turned off or removed.</span>
                </label>
                <ul className="md-risk-reasons">
                  {before.worldRisk.map((r) => (
                    <li key={r}>{r}</li>
                  ))}
                </ul>
              </>
            ) : null}
          </div>
        ) : null}

        {notKept ? null : !isTerminal ? (
          <div>
            <p className="md-mutate-group-head">{isRunning ? 'Working' : 'What WatchTower will do'}</p>
            {progress ? (
              <p className="md-prog" aria-live="polite">
                {progress}
              </p>
            ) : null}
            <ol className="md-steps">
              {steps.map((s) => (
                <li key={s.key} className={`md-step md-step-${s.state}`}>
                  <StepIcon state={s.state} />
                  <span>{s.label}</span>
                </li>
              ))}
            </ol>
          </div>
        ) : refusal ? (
          <div className="md-req-refusal" role="alert">
            <p className="md-mutate-group-head">{refusal.lead}</p>
            <ul className="md-req-list">
              {refusal.problems.map((p) => (
                <li key={p}>{p}</li>
              ))}
            </ul>
          </div>
        ) : (
          <div>
            <p className="md-mutate-group-head">{resultSummary(results) || 'Result'}</p>
            <ul className="md-results" aria-label="Result for each mod">
              {results.map((r) => {
                const backupId = onRequestUndo && !readOnly ? undoable.find((u) => u.row.modId === r.modId)?.backupId : undefined;
                return (
                  <li key={r.modId} className="md-result">
                    <Tag tone={OUTCOME_TONE[r.outcome]}>{r.outcome === 'updated' ? 'Updated' : r.outcome === 'failed' ? 'Failed' : 'Skipped'}</Tag>
                    <span className="md-mrow-name">{r.label}</span>
                    {backupId && onRequestUndo ? (
                      <Button
                        kind="ghost"
                        small
                        className="md-result-undo"
                        aria-label={`Undo the update to ${r.label}`}
                        onClick={() =>
                          onRequestUndo({
                            kind: 'undo',
                            items: [{ modId: r.modId, label: r.label, backupId, backupKind: 'swap' }],
                          })
                        }
                      >
                        Undo
                      </Button>
                    ) : null}
                    {r.why ? <span className="md-result-why">{r.why}</span> : null}
                  </li>
                );
              })}
            </ul>
            <div className="md-mutate-after">
              <Link className="md-link" href={hrefFor('activity')}>
                Open Activity
              </Link>
            </div>
          </div>
        )}

        {shownError ? (
          <div className="md-error-callout" role="alert">
            <p>{shownError.message}</p>
            {phase === 'failed' && !readOnly ? <p className="md-error-next">Check Activity to see what changed, then try again.</p> : null}
            {errState?.showSourcesLink && errState.sourcesHref ? (
              <p className="md-error-next">
                <Link className="md-link" href={errState.sourcesHref}>
                  Open Internet use
                </Link>
              </p>
            ) : null}
          </div>
        ) : null}
      </div>
    </ConfirmDialog>
  );
}
