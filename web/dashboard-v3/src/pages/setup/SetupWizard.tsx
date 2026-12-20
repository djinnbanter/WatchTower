import { useCallback, useEffect, useMemo, useReducer, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { getJson, postJson } from '../../api/client';
import { KEYS, afterSetupWrite } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireConfig, WireOnboardingWizard, WireOutbound, WireOverviewMeta, WireSettings } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { recoveryErrorText, type StorageDoc } from '../../storage/storage-view';
import { engineBody } from '../settings/engineView';
import { hostChoicesOf } from '../settings/hostChoice';
import { formFromSettings, settingsWriteError } from '../settings/settingsView';
import { BUTTONS, FINISH, HEADS, NOTICES, WELCOME, checkLead, eyebrow } from './setupCopy';
import {
  STEPS, connectionChanges, connectionRows, deferRecord, discoveryReducer, engineChoice, historyBody, nextBlockedReason, pauseRecord, hostRowView, portWarning, resumeStep, reviewRows, welcomeFacts, type SetupGate, type SetupRecord,
} from './setupView';
import { SetupRail } from './SetupRail';
import StepBackups, { type BackupGate } from './StepBackups';
import StepConnections from './StepConnections';
import StepDone from './StepDone';
import StepFirstCheck from './StepFirstCheck';
import StepHistory from './StepHistory';
import StepLook from './StepLook';
import StepReview from './StepReview';
import StepTwoStep from './StepTwoStep';
import StepWelcome from './StepWelcome';
import {
  connectionsReadiness, defaultEngine, discoveryPatch, daysFromSettings, engineWriteNeeded, finishBody, footerModel, historyReason, issuesCount, laterNames, laterNote, queueWrite, rowOn, rowsWithCodes, shouldPostPause, tfaGate, togglePick, type CodesPhase, type RailFacts,
} from './wizardState';
import '../settings/engine.css';
import '../settings/settings.css';
import './setup.css';

type Rec = Record<string, unknown>;

/** The owner's first-run setup, all eight steps and the done screen. Mounted by the boot check. */
export default function SetupWizard({ onDone }: { onDone: () => void }) {
  const { session } = useSession();
  const role = session?.role;
  const owner = role === 'owner';
  const qc = useQueryClient();
  const q = { retry: false } as const;
  const wizardQ = useQuery({ queryKey: KEYS.onboardingWizard, queryFn: () => getJson<WireOnboardingWizard>('/api/onboarding/wizard'), refetchOnWindowFocus: false, ...q });
  const configQ = useQuery({ queryKey: KEYS.config, queryFn: () => getJson<WireConfig>('/api/config'), ...q });
  const settingsQ = useQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), ...q });
  const storageQ = useQuery({ queryKey: KEYS.storage, queryFn: () => getJson<StorageDoc>('/api/storage'), refetchInterval: POLL.page, ...q });
  const outboundQ = useQuery({ queryKey: KEYS.outbound, queryFn: () => getJson<WireOutbound>('/api/outbound'), enabled: owner, ...q });
  const metaQ = useQuery({ queryKey: KEYS.overviewMeta, queryFn: () => getJson<WireOverviewMeta>('/api/overview/meta'), ...q });
  const factsQ = useQuery({ queryKey: KEYS.serverFacts, queryFn: () => getJson<Rec>('/api/server-facts'), ...q });
  const liveQ = useQuery({ queryKey: KEYS.live, queryFn: () => getJson<Rec>('/api/live'), ...q });

  const [ready, setReady] = useState(false);
  const [idx, setIdx] = useState(0);
  const [record, setRecord] = useState<SetupRecord>({});
  const [notice, setNotice] = useState('');
  const [err, setErr] = useState('');
  const [busy, setBusy] = useState(false);
  const [daysBad, setDaysBad] = useState(false);
  const [readFailed, setReadFailed] = useState(false);
  const pauseWrites = useRef<Promise<void>>(Promise.resolve());
  const [draftDays, setDraftDays] = useState<number | undefined>();
  const [draftEngine, setDraftEngine] = useState<'json' | 'sqlite' | undefined>();
  const [picked, setPicked] = useState<Record<string, boolean>>({});
  const h1 = useRef<HTMLHeadingElement>(null);
  const first = useRef(true);
  const [disc, dispatchDisc] = useReducer(discoveryReducer, { phase: 'idle' });
  const [backup, setBackup] = useState<BackupGate>({ chosen: false, busy: false, saved: '' });
  const [already] = useState(() => session?.totp_enabled === true);
  const [codes, setCodes] = useState<{ phase: CodesPhase; n: number }>({ phase: 'none', n: 0 });
  const [finishing, setFinishing] = useState(false);
  const [finishFailed, setFinishFailed] = useState(false);
  const [finished, setFinished] = useState(false);
  const onCodes = useCallback((phase: CodesPhase, n = 0) => setCodes((c) => (c.phase === phase && c.n === n ? c : { phase, n })), []);
  const onBackup = useCallback((g: BackupGate) => setBackup(g), []);

  // Read the saved record once. A failed read starts at the first step: never trap the owner.
  useEffect(() => {
    if (ready || wizardQ.isPending) return;
    const reply = wizardQ.data;
    setReadFailed(wizardQ.isError);
    const state = (reply?.state ?? {}) as SetupRecord;
    setRecord(state);
    if (reply?.damaged === true) setNotice(reply.message?.trim() || NOTICES.damaged);
    setIdx(state.completed === true ? 0 : STEPS.findIndex((s) => s.id === resumeStep(state)));
    setReady(true);
  }, [ready, wizardQ.isPending, wizardQ.data]);
  useEffect(() => {
    if (disc.phase === 'done') void afterSetupWrite(qc);
  }, [disc.phase, qc]);
  useEffect(() => {
    if (first.current) first.current = false;
    else h1.current?.focus();
  }, [idx]);

  const step = STEPS[Math.min(idx, STEPS.length - 1)]!;
  const facts = welcomeFacts(metaQ.data, factsQ.data, liveQ.data);
  const port = portWarning(configQ.data, settingsQ.data);
  const hostRow = hostRowView(settingsQ.data?.host);
  const hostChoices = hostChoicesOf(settingsQ.data?.host_choices);
  const hostChoiceNow = settingsQ.data?.host_choice ?? 'auto';
  /** Saves the pick and re-reads settings. Resolves to an error sentence, or an empty string. */
  const saveHost = async (choice: string): Promise<string> => {
    try {
      await postJson('/api/settings', { hostChoice: choice });
      await qc.invalidateQueries({ queryKey: KEYS.settings });
      return '';
    } catch (e) {
      return settingsWriteError(e);
    }
  };
  const rows = useMemo(() => connectionRows(outboundQ.data, settingsQ.data, role), [outboundQ.data, settingsQ.data, role]);
  const choice = engineChoice(storageQ.data, role);
  const days = draftDays ?? daysFromSettings(settingsQ.data);
  const engine = draftEngine ?? defaultEngine(choice.canPickSqlite, storageQ.data?.engine);
  const connectionsReady = connectionsReadiness(owner, outboundQ.data, settingsQ.data, outboundQ.isError, settingsQ.isError);
  const gate: SetupGate = {
    discovery: disc, connectionsReady, backup: { chosen: backup.chosen, saved: backup.saved !== '', busy: backup.busy }, tfa: tfaGate(already, codes.phase),
  };
  const checking = disc.phase === 'starting' || disc.phase === 'running';
  const locked = checking || codes.phase === 'shown';
  const reason = busy || finishing ? FINISH.saving : historyReason(step.id === 'history' && daysBad, nextBlockedReason(step.id, gate));
  const foot = footerModel(idx, reason);

  const go = (to: number, patch: Rec = {}) => {
    const at = Math.min(Math.max(to, 0), STEPS.length - 1);
    const rec = pauseRecord({ ...record, ...patch }, STEPS[at]!.id, Date.now());
    setRecord(rec);
    setIdx(at);
    setErr('');
    if (shouldPostPause(readFailed)) pauseWrites.current = queueWrite(pauseWrites.current, () => postJson('/api/onboarding/wizard', { state: rec }));
  };

  async function saveStep(): Promise<Rec | null> {
    if (step.id === 'history') {
      try {
        await postJson('/api/settings', historyBody(days));
        void afterSetupWrite(qc);
      } catch (e) {
        setErr(settingsWriteError(e));
        return null;
      }
      if (engineWriteNeeded(engine, storageQ.data?.engine, choice.canPickSqlite)) {
        try {
          await postJson('/api/storage/engine', engineBody('sqlite'));
          void qc.invalidateQueries({ queryKey: KEYS.storage });
        } catch (e) {
          setErr(recoveryErrorText(e));
          return null;
        }
      }
      return { baselineDays: days };
    }
    if (step.id === 'first-check') return discoveryPatch(disc);
    if (step.id === 'backups') return { backupsDeferred: false };
    if (step.id === 'two-step') return { totpDeferred: false };
    if (step.id === 'connections') {
      const body = connectionChanges(rows, picked, formFromSettings(settingsQ.data) as Rec);
      if (body) {
        try {
          await postJson('/api/settings', body);
          void afterSetupWrite(qc);
        } catch (e) {
          setErr(settingsWriteError(e));
          return null;
        }
      }
      return { internetUseStep: true };
    }
    return {};
  }

  /** The one write that sets completedAt. It is awaited: only a saved finish shows the done screen. */
  async function finish() {
    if (finishing) return;
    setFinishing(true);
    setFinishFailed(false);
    try {
      // A pause write still in flight could land after the finish and undo it, so wait for it first.
      await pauseWrites.current;
      await postJson('/api/onboarding/wizard', finishBody(record, Date.now()));
    } catch {
      setFinishFailed(true);
      return;
    } finally {
      setFinishing(false);
    }
    setFinished(true);
    void afterSetupWrite(qc);
  }

  const later = (which: 'backups' | 'totp') => go(idx + 1, deferRecord(record, which));

  const next = async () => {
    if (foot.blocked || busy || finishing) return;
    if (step.id === 'review') return finish();
    setBusy(true);
    setErr('');
    try {
      const patch = await saveStep();
      if (patch) go(idx + 1, patch);
    } finally {
      setBusy(false);
    }
  };

  if (!ready) return <div className="su-shell" aria-busy="true" />;
  const server = facts[0]!.v === WELCOME.none ? '' : facts[0]!.v;
  const sparkRow = rows.find((r) => r.key === 'sparkEnabled');
  const autoRow = rows.find((r) => r.key === 'sparkAutoCaptureOnLag');
  const zone = session?.ui_timezone;
  const review = rowsWithCodes(
    reviewRows(record, {
      theme: session?.ui_theme ?? 'dark', accent: session?.ui_accent ?? 'amber', timeLabel: zone ? (zone === 'UTC' ? 'UTC' : zone) : 'this browser', days, engine, engineNow: storageQ.data?.engine, issues: issuesCount(disc),
      sparkLoaded: !!sparkRow, sparkOn: !!sparkRow && rowOn(rows, picked, sparkRow), sparkAuto: !!autoRow && rowOn(rows, picked, autoRow),
      internet: rows.filter((r) => r.group === 'internet' && rowOn(rows, picked, r)).map((r) => r.name), backup: backup.saved, tfa: gate.tfa.on, codes: codes.n, host: settingsQ.data?.host,
    }),
    codes.n,
  );
  const note = laterNote(laterNames(review));
  const deferred = { backups: record.backupsDeferred === true, totp: record.totpDeferred === true };
  const railFacts: RailFacts = {
    theme: session?.ui_theme ?? 'dark', accent: session?.ui_accent ?? 'amber', days, engine, internetOn: rows.filter((r) => r.group === 'internet' && rowOn(rows, picked, r)).length,
    issues: issuesCount(disc), backup: backup.saved, tfa: gate.tfa.on,
  };
  const wikiHref = hrefFor('docs', { wiki: port.wikiSlug });
  if (finished) {
    return (
      <div className="su-shell">
        <SetupRail current={STEPS.length} server={server} deferred={deferred} facts={railFacts} finished onJump={() => {}} />
        <div className="su-col">
          <StepDone server={server} issues={issuesCount(disc)} note={note} onOpen={onDone} />
        </div>
      </div>
    );
  }
  const head = HEADS[step.id]!;

  return (
    <div className="su-shell">
      <SetupRail current={idx} server={server} deferred={deferred} facts={railFacts} onJump={(i) => !busy && !finishing && !locked && go(i)} />
      <div className="su-col">
        <main className="su-main" id="main">
          <div className="su-inner">
            <header>
              <p className="su-eyebrow">{eyebrow(idx, STEPS.length, step.optional)}</p>
              <h1 className="t-title su-title" tabIndex={-1} ref={h1}>
                {head.title}
              </h1>
              <p className="su-lead">{head.lead || checkLead(days)}</p>
            </header>
            {notice ? (
              <div role="note" className="su-notice">
                <span>{notice}</span>
              </div>
            ) : null}
            {step.id === 'welcome' && <StepWelcome facts={facts} port={port} wikiHref={wikiHref} host={{ row: hostRow, current: hostChoiceNow, choices: hostChoices, canChange: owner, onSave: saveHost }} />}
            {step.id === 'look' && <StepLook />}
            {step.id === 'history' && (
              <StepHistory
                key={settingsQ.isSuccess && storageQ.isSuccess ? 'ready' : 'wait'}
                days={days}
                onDays={setDraftDays}
                onInvalid={setDaysBad}
                engine={engine}
                onEngine={setDraftEngine}
                current={storageQ.data?.engine}
                choice={choice}
              />
            )}
            {step.id === 'connections' && (
              <StepConnections rows={rows} picked={picked} owner={owner} failed={outboundQ.isError || settingsQ.isError} onRetry={() => void Promise.all([outboundQ.refetch(), settingsQ.refetch()])} onToggle={(r) => setPicked((p) => togglePick(rows, p, r))} />
            )}
            {step.id === 'first-check' && <StepFirstCheck state={disc} dispatch={dispatchDisc} />}
            {step.id === 'backups' && <StepBackups owner={owner} webhookOn={settingsQ.data?.backup_webhook_enabled === true} saved={backup.saved} onGate={onBackup} />}
            {step.id === 'two-step' && <StepTwoStep already={already} phase={codes.phase} onPhase={onCodes} />}
            {step.id === 'review' && (
              <StepReview rows={review} note={note} port={port} wikiHref={wikiHref} onEdit={(id) => go(STEPS.findIndex((s) => s.id === id))} failed={finishFailed} busy={finishing} onRetry={() => void finish()} />
            )}
            {err ? (
              <p className="st-err" role="alert">
                {err}
              </p>
            ) : null}
          </div>
        </main>
        <footer className="su-foot">
          <div className="su-foot-in">
            {foot.showBack ? (
              <Button kind="ghost" disabled={busy || finishing || locked} onClick={() => go(idx - 1)}>
                {BUTTONS.back}
              </Button>
            ) : null}
            <span className="su-foot-gap" />
            <span className="su-reason" aria-live="polite">
              {foot.reason}
            </span>
            {step.id === 'backups' && backup.saved === '' && !backup.busy ? (
              <Button kind="ghost" onClick={() => later('backups')}>
                {BUTTONS.later}
              </Button>
            ) : null}
            {step.id === 'two-step' && !gate.tfa.on ? (
              <Button kind="ghost" onClick={() => later('totp')}>
                {BUTTONS.skip}
              </Button>
            ) : null}
            <Button aria-disabled={foot.blocked || busy || finishing} onClick={() => void next()}>
              {foot.nextLabel}
            </Button>
          </div>
        </footer>
      </div>
    </div>
  );
}
