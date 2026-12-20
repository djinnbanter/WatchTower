import { useEffect, useReducer, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { KEYS } from '../../api/keys';
import { totpConfirm, totpSetup } from '../../auth/api';
import { Button } from '../../kit/Button';
import { copyText } from '../../lib/copyText';
import { accountError, codeDigits, confirmError, confirmProblem, groupKey, setupReady, totpStep, type TotpState } from '../settings/accountView';
import { BACKUP_UI, TWO_STEP, TWO_STEP_UI } from './setupCopy';
import { Tick } from './SetupRail';
import type { CodesPhase } from './wizardState';
import '../settings/account.css';

/** Copy text to the clipboard and say so. The button is the only place the text leaves. */
export function CopyButton({ text, label }: { text: string; label: string }) {
  const [said, setSaid] = useState('');
  return (
    <>
    <Button
      kind="ghost"
      small
      onClick={() => {
        void copyText(text).then((outcome) => {
          if (outcome === 'copied') {
            setSaid(BACKUP_UI.copied);
            window.setTimeout(() => setSaid(''), 2500);
          }
        });
      }}
    >
      {said || label}
    </Button>
    <span className="sr-only" role="status">{said}</span>
    </>
  );
}

type Props = { already: boolean; phase: CodesPhase; onPhase: (p: CodesPhase, codes?: number) => void };

/** Step 7: the Settings two-step flow (scan, confirm, recovery codes once) inside the wizard. Key and codes live only in this component's state. */
export default function StepTwoStep({ already, phase, onPhase }: Props) {
  const qc = useQueryClient();
  const [state, dispatch] = useReducer(totpStep, { step: 'idle' } as TotpState);
  const [askPw, setAskPw] = useState(false);
  const [pw, setPw] = useState('');
  const [code, setCode] = useState('');
  const [problem, setProblem] = useState('');
  const [ticked, setTicked] = useState(phase === 'saved');
  useEffect(() => {
    if (state.step === 'codes') onPhase(ticked ? 'saved' : 'shown', state.codes.length);
  }, [state, ticked, onPhase]);

  const start = useMutation({
    mutationFn: () => totpSetup(pw),
    onSuccess: (r) => {
      setPw('');
      setAskPw(false);
      setProblem('');
      dispatch({ type: 'started', secret: r.secret, qr: r.qr_data_url });
    },
    onError: (e) => setProblem(accountError(e, TWO_STEP_UI.startFailed)),
  });
  const confirm = useMutation({
    mutationFn: () => totpConfirm(codeDigits(code)),
    onSuccess: (r) => {
      setCode('');
      setProblem('');
      dispatch({ type: 'confirmed', codes: r.recovery_codes });
      void qc.invalidateQueries({ queryKey: KEYS.authSession });
    },
    onError: (e) => setProblem(confirmError(e)),
  });

  const cancel = () => {
    setCode('');
    setProblem('');
    dispatch({ type: 'cancel' });
  };
  const err = problem ? (
    <p className="st-err" role="alert">
      {problem}
    </p>
  ) : null;

  if (state.step === 'codes') {
    return (
      <div className="su-stack su-enter">
        <p className="su-on">
          <Tick size={18} sw={2.2} />
          <b>{TWO_STEP.on}</b>
        </p>
        <div className="su-box-panel">
          <p className="su-box-h">{TWO_STEP.codesHead}</p>
          <p className="su-box-p">{TWO_STEP.codesBody}</p>
          <ul className="ac-codes" aria-label={TWO_STEP_UI.codesLabel}>
            {state.codes.map((c) => (
              <li key={c}>{c}</li>
            ))}
          </ul>
          <div className="su-codes-foot">
            <CopyButton text={state.codes.join(' ')} label={TWO_STEP.copy} />
            <label className="su-tick">
              <input type="checkbox" checked={ticked} onChange={(e) => setTicked(e.target.checked)} />
              {TWO_STEP.saved}
            </label>
          </div>
        </div>
      </div>
    );
  }
  if (state.step === 'confirm') {
    return (
      <form
        className="su-stack su-enter"
        onSubmit={(e) => {
          e.preventDefault();
          const p = confirmProblem(code);
          setProblem(p);
          if (!p && !confirm.isPending) confirm.mutate();
        }}
      >
        <div className="su-box-panel ac-qr-row">
          {state.qr ? (
            <div className="ac-qr" role="img" aria-label="QR code to scan with your authenticator app">
              <img src={state.qr} alt="" width={140} height={140} />
            </div>
          ) : null}
          <div className="su-grow">
            <p className="su-box-k">{TWO_STEP.scan}</p>
            <p className="su-box-h">{TWO_STEP.scanHead}</p>
            <p className="su-box-p">{TWO_STEP.typeKey}</p>
            <code className="su-key">{groupKey(state.secret)}</code>
          </div>
        </div>
        <div className="su-box-panel">
          <p className="su-box-k">{TWO_STEP.confirm}</p>
          <label className="su-box-h" htmlFor="su-code">
            {TWO_STEP.confirmLabel}
          </label>
          <div className="su-code-row">
            <input
              id="su-code"
              className="ac-code"
              type="text"
              inputMode="numeric"
              maxLength={6}
              autoComplete="one-time-code"
              placeholder="123456"
              autoFocus
              value={code}
              aria-invalid={problem !== ''}
              onChange={(e) => {
                setCode(e.target.value);
                setProblem('');
              }}
            />
            <Button type="submit" aria-disabled={confirm.isPending}>
              {TWO_STEP.confirmButton}
            </Button>
            <Button kind="ghost" onClick={cancel}>
              {TWO_STEP_UI.cancel}
            </Button>
          </div>
          {err}
        </div>
      </form>
    );
  }
  if (already || phase === 'saved') {
    return (
      <p className="su-on su-enter">
        <Tick size={18} sw={2.2} />
        <b>{already ? TWO_STEP_UI.already : TWO_STEP.on}</b>
      </p>
    );
  }
  return (
    <div className="su-stack su-enter">
      <div className="su-box-panel su-need">
        <div className="su-grow">
          <p className="su-box-h">{TWO_STEP.needApp}</p>
          <p className="su-box-p">{TWO_STEP.needAppBody}</p>
        </div>
        {askPw ? null : <Button onClick={() => setAskPw(true)}>{TWO_STEP.start}</Button>}
      </div>
      {askPw ? (
        <form
          className="su-box-panel"
          onSubmit={(e) => {
            e.preventDefault();
            if (setupReady(pw, '', false) && !start.isPending) start.mutate();
          }}
        >
          <label className="su-box-h" htmlFor="su-pw">
            {TWO_STEP_UI.password}
          </label>
          <div className="su-code-row">
            <input id="su-pw" className="su-pw" type="password" autoComplete="current-password" autoFocus value={pw} onChange={(e) => setPw(e.target.value)} />
            <Button type="submit" aria-disabled={!setupReady(pw, '', false) || start.isPending}>
              {TWO_STEP_UI.show}
            </Button>
            <Button
              kind="ghost"
              onClick={() => {
                setPw('');
                setProblem('');
                setAskPw(false);
              }}
            >
              {TWO_STEP_UI.cancel}
            </Button>
          </div>
          {err}
        </form>
      ) : null}
    </div>
  );
}
