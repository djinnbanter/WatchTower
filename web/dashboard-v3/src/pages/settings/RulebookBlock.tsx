import { useEffect, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { getJson, postJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import type { WireRulebook, WireSettings } from '../../api/wire.gen';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { ErrorState, LoadingState } from '../../kit/States';
import { SwitchButton } from './EngineParts';
import {
  OWNER_ONLY_SWITCH_TEXT,
  SETTINGS_LOADING_TIP,
  rulebookTurnOnPayload,
  PIN_PLACEHOLDER,
  ACTION_HELP,
  PIN_HELP,
  actionLabel,
  rulebookHead,
  VIEW_ONLY_ACTIONS_TEXT,
  actionBody,
  buttonStates,
  parseUpdate,
  pinProblem,
  pinView,
  plateLines,
  dimReason,
  rulebookErrorLine,
  rulebookLine,
  shownActions,
  sourceWord,
  statusLine,
  type RulebookLine,
  type UpdateAction,
} from './rulebookView';
import { settingsWriteError } from './settingsView';
import './engine.css';
import './about/about.css';

/** The version inside the jar: the builtin source, else the merged version without its build suffix. */
const builtinOf = (book: WireRulebook | undefined): string | null => book?.sources?.find((x) => x.source === 'builtin')?.version ?? book?.merged_version?.split('+')[0] ?? null;

/** The two reads the rulebook needs, shared by the block and the Status page row (React Query keeps one copy). */
function useRulebookReads() {
  const bookQ = useQuery({ queryKey: KEYS.rulebook, queryFn: () => getJson<WireRulebook>('/api/rulebook'), retry: false });
  const settingsQ = useQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), retry: false });
  const { session } = useSession();
  const zone = session?.ui_timezone || undefined;
  const update = parseUpdate(bookQ.data?.update);
  const source = sourceWord(update.source, (settingsQ.data as { rulebook_source?: unknown } | undefined)?.rulebook_source);
  const builtin = builtinOf(bookQ.data);
  const now = new Date();
  const summary: RulebookLine | null = bookQ.data ? rulebookLine(update, source, builtin, now, zone) : null;
  return { bookQ, settingsQ, session, zone, update, source, now, summary };
}

/** The rulebook's one sentence, for a heading line elsewhere on About. Null until the rulebook has loaded. */
export function useRulebookSummary(): RulebookLine | null {
  return useRulebookReads().summary;
}

type Props = {
  focus: boolean;
  openAdvanced?: boolean;
  /** The rulebook's own Check now, run by AboutPanel. Left out, the card has no check button. */
  check?: RulebookCheck;
};

/** Check now for the rulebook: what to run, whether it is running, and why the last one could not be sent. */
export type RulebookCheck = { run: () => void; pending: boolean; error: string };

/**
 * The rulebook card in Settings > About. The head holds the one updates switch; the body leads with the version in use and
 * one meta line (source, download time, what the last check found). Advanced adds only what that does not say: the
 * built-in and previous versions with the actions beside them, and the pin. `focus` scrolls here and puts the cursor on
 * it. Check now sits on the meta line for admins and the owner while updates are on; the server skips checks while they are
 * off.
 */
export function RulebookBlock({ focus, openAdvanced = false, check }: Props) {
  const { bookQ, settingsQ, session, zone, update, source, now, summary } = useRulebookReads();
  const qc = useQueryClient();
  const role = session?.role;
  const headRef = useRef<HTMLHeadingElement>(null);
  const [pinText, setPinText] = useState('');
  const [line, setLine] = useState('');
  const [problem, setProblem] = useState('');
  const [advOpen, setAdvOpen] = useState(openAdvanced);
  const act = useMutation({
    mutationFn: (v: { action: UpdateAction; version?: string }) => postJson<unknown>('/api/rulebook/update', actionBody(v.action, v.version)),
    onMutate: () => {
      setProblem('');
      setLine('');
    },
    onSuccess: (res, v) => {
      setProblem('');
      setLine(statusLine(v.action, res));
      if (v.action === 'pin') setPinText('');
    },
    onError: (e) => {
      setLine('');
      setProblem(rulebookErrorLine(e));
    },
    onSettled: () => {
      for (const queryKey of [KEYS.rulebook, KEYS.rulebookRules, KEYS.overviewMeta, KEYS.settings]) void qc.invalidateQueries({ queryKey });
    },
  });

  /** The same write Internet use makes: turning updates on also picks the official source. */
  const flip = useMutation({
    mutationFn: (on: boolean) => postJson('/api/settings', rulebookTurnOnPayload({ RULEBOOK_UPDATES: on }, settingsQ.data)),
    onMutate: () => {
      setProblem('');
      setLine('');
    },
    onError: (e) => setProblem(settingsWriteError(e)),
    onSettled: () => {
      for (const queryKey of [KEYS.outbound, KEYS.settings, KEYS.rulebook, KEYS.rulebookRules, KEYS.overviewMeta]) void qc.invalidateQueries({ queryKey });
    },
  });

  const ready = Boolean(bookQ.data);
  useEffect(() => {
    if (!focus || !ready) return;
    const el = headRef.current;
    el?.scrollIntoView?.({ block: 'start' });
    el?.focus({ preventScroll: true });
  }, [focus, ready]);

  if (bookQ.isPending) return <LoadingState what="rulebook updates" />;
  if (!bookQ.data || !summary)
    return (
      <ErrorState
        error={bookQ.error}
        action={
          <Button kind="ghost" small onClick={() => void bookQ.refetch()}>
            Try again
          </Button>
        }
      />
    );

  const builtin = builtinOf(bookQ.data);
  const canAct = role === 'owner' || role === 'admin';
  const head = rulebookHead(update, source, builtin, now, zone, canAct && check !== undefined);
  const showCheck = check !== undefined && canAct && update.updatesEnabled;
  const facts = plateLines(update, builtin);
  const can = buttonStates(update, source, role, pinText);
  const busy = act.isPending || flip.isPending;
  const owner = role === 'owner';
  const pin = pinView(update, role, pinText);
  const pinBad = pinProblem(pinText);
  const press = (action: UpdateAction, version?: string) => act.mutate({ action, version });

  const control = (action: 'builtin' | 'official' | 'rollback') => (
    <li key={action} className="rb-act">
      <Button kind="ghost" small disabled={!can[action] || busy} title={dimReason(action, update, source, role, pinText) ?? undefined} onClick={() => press(action)}>
        {actionLabel(action, update, builtin)}
      </Button>
      <span className="rb-act-help">{ACTION_HELP[action]}</span>
    </li>
  );

  const updatesSwitch = (
    <span className="rb-sw">
      <span id="rb-sw-l" className="rb-sw-label">
        <span aria-hidden="true">Updates</span>
        <span className="sr-only">Check for new rulebooks</span>
      </span>
      <SwitchButton
        on={update.updatesEnabled}
        disabled={!owner || busy || !settingsQ.data}
        labelledBy="rb-sw-l"
        title={!owner ? OWNER_ONLY_SWITCH_TEXT : settingsQ.data ? undefined : SETTINGS_LOADING_TIP}
        onClick={() => flip.mutate(!update.updatesEnabled)}
      />
    </span>
  );

  const pinBlock = canAct ? (
    <div className="rb-pin-block">
      <div className="rb-pin-text">
        <span className="rb-pin-title">{pin.pinned ? `Pinned to ${pin.pinned}` : 'Pin a version'}</span>
        <span className="rb-pin-help">{PIN_HELP}</span>
      </div>
      {pin.pinned ? (
        <Button kind="ghost" small disabled={!pin.canPress || busy} onClick={() => press('pin', '')}>
          {pin.button}
        </Button>
      ) : (
        <form
          className="rb-pin"
          onSubmit={(e) => {
            e.preventDefault();
            if (pin.canPress && !busy) press('pin', pinText);
          }}
        >
          <input
            id="rb-pin-in"
            className="en-input rb-pin-input"
            aria-label="Version to pin"
            value={pinText}
            placeholder={PIN_PLACEHOLDER}
            maxLength={64}
            disabled={busy}
            aria-invalid={pinBad ? true : undefined}
            aria-describedby={pinBad ? 'rb-pin-err' : undefined}
            onChange={(e) => setPinText(e.target.value)}
          />
          <Button kind="ghost" small type="submit" disabled={!pin.canPress || busy}>
            {pin.button}
          </Button>
        </form>
      )}
      {pinBad ? (
        <p id="rb-pin-err" className="en-err rb-pin-err">
          {pinBad}
        </p>
      ) : null}
    </div>
  ) : null;

  const body = (
    <>
      <div className="rb-lead">
        <span className="rb-version">{head.version}</span>
        <div className="rb-meta-row">
          <span className="rb-meta-text">
            <span className={`rb-meta rb-meta-${head.tone}`} role={head.tone === 'serious' ? 'alert' : undefined}>
              {head.meta}
            </span>
            {head.detail ? <span className="rb-meta rb-meta-serious">{head.detail}</span> : null}
          </span>
          {showCheck ? (
            <Button kind="ghost" small disabled={check.pending || busy} onClick={check.run}>
              {check.pending ? 'Checking…' : 'Check now'}
            </Button>
          ) : null}
        </div>
        {check?.error ? (
          <p role="alert" className="en-err">
            {check.error}
          </p>
        ) : null}
      </div>
      <Disclosure summary="Advanced" open={advOpen} onToggle={setAdvOpen}>
        <div className="rb-adv">
          <dl className="rb-facts">
            {facts.map((f) => (
              <div key={f.label}>
                <dt>{f.label}</dt>
                <dd>{f.value}</dd>
              </div>
            ))}
          </dl>
          {canAct ? <ul className="rb-acts">{shownActions(update, source).map(control)}</ul> : <p className="en-foot rb-viewonly">{VIEW_ONLY_ACTIONS_TEXT}</p>}
        </div>
        {pinBlock}
      </Disclosure>
      <p role="status" className="en-foot rb-status">
        {line}
      </p>
      {problem ? (
        <p role="alert" className="en-err">
          {problem}
        </p>
      ) : null}
    </>
  );

  return (
    <section className="en-panel rb-card" aria-labelledby="rb-h">
      <div className="en-head">
        <span className="en-head-main">
          <h3 id="rb-h" ref={headRef} tabIndex={-1} className="en-h">
            Rulebook
          </h3>
        </span>
        {updatesSwitch}
      </div>
      <div className="en-body">{body}</div>
    </section>
  );
}

export default RulebookBlock;
