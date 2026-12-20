import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { Mark, Wordmark } from '../app/Wordmark';
import { changePassword, fetchSession, login, submitTotp } from '../auth/api';
import { TOTP_EXPIRED } from '../auth/notices';
import { useSession } from '../auth/useSession';
import { Button } from '../kit/Button';
import { copyText } from '../lib/copyText';
import { errorText } from '../kit/format';
import { Toggle } from '../kit/Toggle';
import {
  SESSION_NOT_KEPT,
  accountChecklist,
  bootErrorFor,
  canSubmit,
  codeRejected,
  gateMoved,
  isBadCredentials,
  changeErrorText,
  checkNewAccount,
  BIND_EXPOSED_TITLE,
  FRAME_TITLE,
  RESET_COMMAND,
  signInErrorText,
  submitState,
  totpErrorText,
  type SubmitState,
} from './auth-copy';
import './auth.css';

type Frame = keyof typeof FRAME_TITLE;
type Shown = { title: string; detail?: string };

const EYEBROW: Partial<Record<Frame, string>> = {
  totp: 'Step 2 of 2',
  change: 'First sign-in',
};

/** Sends only when the state machine allows it; the button state follows. */
function useSubmit() {
  const state = useRef<SubmitState>('idle');
  const [pending, setPending] = useState(false);
  const dispatch = (event: 'submit' | 'fail' | 'success' | 'stuck') => {
    const next = submitState(state.current, event);
    state.current = next.state;
    setPending(next.state === 'pending');
    return next.send;
  };
  return { pending, dispatch };
}

const FORM_GRID = { display: 'grid', gap: 18 } as const;

export function AuthScreen({ gate }: { gate: Frame }) {
  const { session, sessionError } = useSession();

  useEffect(() => {
    document.title = FRAME_TITLE[gate];
    return () => {
      document.title = 'WatchTower';
    };
  }, [gate]);

  return (
    <div className="au-page">
      <div className="au-brand">
        <Mark height={56} />
        <div className="au-brand-text">
          <Wordmark size={28} />
          <span className="au-tag">Keeps an eye on your server for you.</span>
        </div>
      </div>
      <main className="au-card" aria-labelledby="au-h">
        {EYEBROW[gate] ? <div className="au-eyebrow">{EYEBROW[gate]}</div> : null}
        <div className="au-body">
          {gate === 'login' ? <LoginFrame firstTime={!!session?.security_update} exposed={!!session?.bind_exposed} bootError={bootErrorFor(session, sessionError)} /> : null}
          {gate === 'totp' ? <TotpFrame /> : null}
          {gate === 'change' ? <ChangeFrame /> : null}
          {gate === 'role' ? <RoleFrame /> : null}
        </div>
      </main>
      <p className="au-foot">WatchTower runs on this Minecraft server. What it writes stays in the server's watchtower folder.</p>
    </div>
  );
}

function Heading({ children, lead, focus }: { children: ReactNode; lead?: ReactNode; focus?: boolean }) {
  const ref = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    if (focus) ref.current?.focus();
  }, [focus]);
  return (
    <div>
      <h1 id="au-h" ref={ref} tabIndex={focus ? -1 : undefined} className="au-h1">
        {children}
      </h1>
      {lead ? <p className="au-lead">{lead}</p> : null}
    </div>
  );
}

type FieldProps = {
  label: ReactNode;
  hint?: string;
  value: string;
  onChange: (v: string) => void;
  type?: string;
  name: string;
  autoComplete: string;
  invalid?: boolean;
  describedBy?: string;
  autoFocus?: boolean;
  maxLength?: number;
  inputMode?: 'numeric' | 'text';
  placeholder?: string;
};

function Field({ label, hint, onChange, invalid, describedBy, ...input }: FieldProps) {
  return (
    <label className="au-field">
      {label}
      {hint ? <span className="au-field-hint"> {hint}</span> : null}
      <input className="au-input" spellCheck={false} {...input} aria-invalid={invalid || undefined} aria-describedby={invalid ? describedBy : undefined} onChange={(e) => onChange(e.target.value)} />
    </label>
  );
}

function Detail({ text }: { text: string }) {
  const i = text.indexOf(RESET_COMMAND);
  if (i < 0) return <p>{text}</p>;
  return (
    <p>
      {text.slice(0, i)}
      <code className="au-code">{RESET_COMMAND}</code>
      {text.slice(i + RESET_COMMAND.length)}
    </p>
  );
}

const ERROR_ID = 'au-error';

function ErrorBox({ shown, id = ERROR_ID }: { shown?: Shown; id?: string }) {
  if (!shown) return null;
  return (
    <div role="alert" id={id} className="au-alert">
      <p className="au-alert-title">{shown.title}</p>
      {shown.detail ? <Detail text={shown.detail} /> : null}
    </div>
  );
}

function Chevron() {
  return (
    <svg className="au-chev" aria-hidden="true" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
      <path d="M6 3l5 5-5 5" />
    </svg>
  );
}

function LoginFrame({ firstTime, exposed, bootError }: { firstTime: boolean; exposed: boolean; bootError?: Shown }) {
  const { notice, onSignedIn } = useSession();
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [remember, setRemember] = useState(false);
  const { pending, dispatch } = useSubmit();
  const [error, setError] = useState<Shown>();
  const [badFields, setBadFields] = useState(false);
  const [copied, setCopied] = useState(false);
  const [announced, setAnnounced] = useState('');
  const ready = canSubmit(pending, [username, password]);

  // The region renders empty first, then fills, so screen readers announce it.
  useEffect(() => {
    setAnnounced(notice ?? '');
  }, [notice]);

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (!ready || !dispatch('submit')) return;
    setError(undefined);
    setBadFields(false);
    try {
      await login(username, password, remember);
      dispatch('success');
      if (!gateMoved('login', await onSignedIn())) {
        setError(SESSION_NOT_KEPT);
        dispatch('stuck');
      }
    } catch (err) {
      setError(signInErrorText(err));
      setBadFields(isBadCredentials(err));
      dispatch('fail');
    }
  }

  async function copy() {
    const outcome = await copyText(RESET_COMMAND);
    if (outcome === 'copied') {
      setCopied(true);
    }
  }

  const where = (
    <>
      Sign in as <code className="au-code">watchtower</code>. The password is in <code className="au-code">watchtower/first-password.txt</code> on the server
    </>
  );

  return (
    <form onSubmit={submit} style={FORM_GRID}>
      <Heading>Sign in</Heading>
      <ErrorBox shown={bootError} id="au-boot-error" />
      <p role="status" className="au-notice">
        {announced}
      </p>
      {firstTime ? (
        <div role="note" className="au-note">
          <p className="au-note-title">First time here?</p>
          <p>{where}. The server console names that file but never prints the password. You choose your own password straight after.</p>
        </div>
      ) : null}
      <Field label="Username" name="username" autoComplete="username" value={username} onChange={setUsername} invalid={badFields} describedBy={ERROR_ID} autoFocus />
      <Field label="Password" type="password" name="password" autoComplete="current-password" value={password} onChange={setPassword} invalid={badFields} describedBy={ERROR_ID} />
      <Toggle checked={remember} onChange={setRemember}>
        <span className="au-remember-label">
          <span className="au-remember-title">Keep me signed in for 7 days</span>
          <span className="au-remember-sub">Without this, you are signed out after 24 hours.</span>
        </span>
      </Toggle>
      <ErrorBox shown={error} />
      <Button type="submit" className="au-submit" disabled={!ready}>
        {pending ? 'Signing in' : 'Sign in'}
      </Button>
      {!firstTime ? (
        <details className="au-fold">
          <summary>
            <Chevron />
            First time signing in?
          </summary>
          <p className="au-fold-body">{where}, and you choose your own straight after.</p>
        </details>
      ) : null}
      <details className="au-fold">
        <summary>
          <Chevron />
          Forgot your password?
        </summary>
        <div className="au-fold-body">
          <p>Run this in the server console. It sets a new owner password and saves it in watchtower/first-password.txt.</p>
          <code className="au-code au-cmd">{RESET_COMMAND}</code>
          <span>
            <Button kind="ghost" onClick={copy}>
              {copied ? 'Copied' : 'Copy command'}
            </Button>
          </span>
        </div>
      </details>
      {exposed ? (
        <div role="note" className="au-alert">
          <p className="au-alert-title">{BIND_EXPOSED_TITLE}</p>
          <p>Don't expose it to the open internet. Use localhost or an SSH tunnel. See Security and Access in the docs.</p>
        </div>
      ) : null}
    </form>
  );
}

function TotpFrame() {
  const { onSignedIn, signOut, endSession } = useSession();
  const [recovery, setRecovery] = useState(false);
  const [code, setCode] = useState('');
  const { pending, dispatch } = useSubmit();
  const [error, setError] = useState<Shown>();
  const [rejected, setRejected] = useState(false);
  const ready = canSubmit(pending, [code.trim()]);

  function switchMode() {
    setRecovery((r) => !r);
    setCode('');
    setError(undefined);
    setRejected(false);
  }

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (!ready || !dispatch('submit')) return;
    setError(undefined);
    setRejected(false);
    try {
      await submitTotp(code.trim(), recovery);
      dispatch('success');
      if (!gateMoved('totp', await onSignedIn())) {
        setError(SESSION_NOT_KEPT);
        dispatch('stuck');
      }
    } catch (err) {
      const t = totpErrorText(err);
      if (t.backToLogin) {
        endSession(t.notice ?? TOTP_EXPIRED);
        return;
      }
      setError(t);
      setRejected(codeRejected(err));
      dispatch('fail');
    }
  }

  return (
    <form onSubmit={submit} style={FORM_GRID}>
      <Heading lead={recovery ? 'Enter one of the recovery codes you saved when you turned two-step on. Each works once.' : 'Open your authenticator app and enter the 6-digit code for WatchTower.'}>
        Two-step sign-in
      </Heading>
      <Field
        label={recovery ? 'Recovery code' : '6-digit code'}
        name="totp"
        autoComplete="one-time-code"
        inputMode={recovery ? 'text' : 'numeric'}
        placeholder={recovery ? 'ABCD-EFGH-IJKL' : '123456'}
        maxLength={recovery ? 32 : 8}
        value={code}
        onChange={setCode}
        invalid={rejected}
        describedBy={ERROR_ID}
        autoFocus
      />
      <span>
        <button type="button" className="au-link" onClick={switchMode}>
          {recovery ? 'Use the 6-digit code instead' : 'Lost your phone? Use a recovery code'}
        </button>
      </span>
      <ErrorBox shown={error} />
      <Button type="submit" className="au-submit" disabled={!ready}>
        {pending ? 'Verifying' : 'Continue'}
      </Button>
      <span>
        <button type="button" className="au-link" onClick={() => void signOut()}>
          Sign in as someone else
        </button>
      </span>
    </form>
  );
}

function ChangeFrame() {
  const { onSignedIn } = useSession();
  const [username, setUsername] = useState('');
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [confirm, setConfirm] = useState('');
  const { pending, dispatch } = useSubmit();
  const [error, setError] = useState<Shown>();

  const valid = checkNewAccount(username, next, confirm).length === 0;
  const ready = valid && canSubmit(pending, [username, current, next, confirm]);

  async function submit(e: FormEvent) {
    e.preventDefault();
    if (!ready || !dispatch('submit')) return;
    setError(undefined);
    try {
      await changePassword(current, next, username);
      dispatch('success');
      if (!gateMoved('change', await onSignedIn())) {
        setError(SESSION_NOT_KEPT);
        dispatch('stuck');
      }
    } catch (err) {
      setError(changeErrorText(err));
      dispatch('fail');
    }
  }

  return (
    <form onSubmit={submit} style={FORM_GRID}>
      <Heading lead="Pick your own username and password. The starting login stops working once you save.">Make it yours</Heading>
      <Field label="New username" name="username" autoComplete="username" value={username} onChange={setUsername} autoFocus />
      <Field label="Current password" hint="(the one you just used)" type="password" name="current-password" autoComplete="current-password" value={current} onChange={setCurrent} />
      <Field label="New password" type="password" name="new-password" autoComplete="new-password" value={next} onChange={setNext} />
      <Field label="New password again" type="password" name="confirm-password" autoComplete="new-password" value={confirm} onChange={setConfirm} />
      <ul className="au-checks" aria-label="What the new login needs">
        {accountChecklist(username, next, confirm).map((c) => (
          <li key={c.text} data-ok={c.ok}>
            <span className="au-mark" aria-hidden="true">
              {c.ok ? '✓' : '○'}
            </span>
            <span>
              {c.text}
              <span className="sr-only">{c.ok ? ', done' : ', not yet'}</span>
            </span>
          </li>
        ))}
      </ul>
      <ErrorBox shown={error} />
      <Button type="submit" className="au-submit" disabled={!ready}>
        {pending ? 'Saving' : 'Save and continue'}
      </Button>
    </form>
  );
}

function RoleFrame() {
  const { refresh, signOut } = useSession();
  const { pending, dispatch } = useSubmit();
  const [error, setError] = useState<Shown>();
  const mounted = useRef(true);

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);

  async function retry() {
    if (!dispatch('submit')) return;
    setError(undefined);
    try {
      await fetchSession();
      await refresh();
    } catch (err) {
      const t = errorText(err);
      setError({ title: t.title, detail: t.detail });
      dispatch('fail');
      return;
    }
    // Still mounted means the gate did not move, so the role is still unread.
    if (mounted.current) {
      setError({ title: "WatchTower still couldn't read your role.", detail: 'Try again, or sign in as someone else.' });
      dispatch('fail');
    }
  }

  return (
    <div style={FORM_GRID}>
      <Heading focus lead="WatchTower couldn't read whether your account is an owner, admin or viewer, so it won't open the desk yet. Try again.">
        Signed in, but stuck
      </Heading>
      <ErrorBox shown={error} />
      <Button className="au-submit" onClick={() => void retry()} disabled={pending}>
        {pending ? 'Retrying' : 'Retry'}
      </Button>
      <span>
        <button type="button" className="au-link" onClick={() => void signOut()}>
          Sign in as someone else
        </button>
      </span>
    </div>
  );
}
