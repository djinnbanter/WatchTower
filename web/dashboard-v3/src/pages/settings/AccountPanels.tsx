import { useEffect, useMemo, useReducer, useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { navigate } from 'wouter/use-browser-location';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import {
  type AccentChoice,
  type DensityChoice,
  type FontChoice,
  type MotionChoice,
  type SpacingChoice,
  type ThemeChoice,
} from '../../app/appearance';
import { loadFont } from '../../app/fontLoader';
import { previewAppearance } from '../../app/AppearanceProvider';
import { changePassword, linkMinecraft, saveAppearance, totpConfirm, totpDisable, totpSetup } from '../../auth/api';
import { SESSION_KEY, useSession } from '../../auth/useSession';
import type { AuthSession } from '../../auth/types';
import { Button } from '../../kit/Button';
import { copyText } from '../../lib/copyText';
import { Tag } from '../../kit/Tag';
import { useToast } from '../../kit/Toast';
import {
  APPEARANCE_SAVE_FAILED,
  PASSWORD_DONE,
  ZONE_SAVE_FAILED,
  accentChoice,
  accountError,
  accountLinks,
  accountTile,
  appearanceBody,
  browserZone,
  codeDigits,
  confirmError,
  confirmProblem,
  densityChoice,
  fontChoice,
  motionChoice,
  spacingChoice,
  groupKey,
  mcChange,
  mcSelect,
  offProblem,
  othersLine,
  passwordCheck,
  playerOptions,
  sessionWithAppearance,
  sessionWithLink,
  setupReady,
  showingIn,
  themeChoice,
  totpStep,
  twoStepTag,
  zoneChoice,
  zoneDebouncer,
  zoneForMode,
  zoneList,
  zoneMode,
  type TotpState,
  type ZoneMode,
} from './accountView';
import { AppearanceRows } from './appearance/AppearanceRows';
import type { AppearanceUi } from './appearance/parts';
import './account.css';

function useSessionWrite() {
  const qc = useQueryClient();
  return (update?: (s: AuthSession) => AuthSession) => {
    if (update) qc.setQueryData<AuthSession>(SESSION_KEY, (prev) => (prev ? update(prev) : prev));
    void qc.invalidateQueries({ queryKey: KEYS.authSession });
  };
}

/** Copy text to the clipboard and say so for two seconds. The button is the only place the text can leave. */
function CopyButton({ text, label }: { text: string; label: string }) {
  const [said, setSaid] = useState('');
  return (
    <Button
      kind="ghost"
      small
      onClick={() => {
        void copyText(text).then((outcome) => {
          if (outcome === 'copied') {
            setSaid('Copied');
            window.setTimeout(() => setSaid(''), 2500);
          }
        });
      }}
    >
      {said || label}
    </Button>
  );
}

function Err({ text }: { text: string }) {
  return text ? (
    <p className="ac-err" role="alert">
      {text}
    </p>
  ) : null;
}

// ---------- You ----------

function Row({ label, help, id, error, children }: { label: string; help: string; id: string; error?: string; children: ReactNode }) {
  return (
    <div className="ac-row">
      <div style={{ minWidth: 0 }}>
        <label htmlFor={id} className="ac-row-label">
          {label}
        </label>
        <p className="ac-row-help">{help}</p>
        {error && (
          <p className="ac-row-err" role="alert">
            {error}
          </p>
        )}
      </div>
      {children}
    </div>
  );
}

function YouPanel({ session }: { session: AuthSession }) {
  const write = useSessionWrite();
  const toast = useToast();
  const tile = accountTile(session);
  const [error, setError] = useState('');
  const players = useQuery({ queryKey: KEYS.players, queryFn: () => getJson<unknown>('/api/players'), staleTime: 30_000, retry: false });
  const roster = useMemo(() => playerOptions(players.data), [players.data]);
  const select = mcSelect(session, roster);
  const m = useMutation({
    mutationFn: linkMinecraft,
    onSuccess: (reply) => {
      setError('');
      write((s) => sessionWithLink(s, reply));
      toast.show({ id: 'account-mc', text: reply.minecraft_uuid ? `Linked to ${reply.minecraft_name || 'your player'}.` : 'Link removed.' });
    },
    onError: (err) => setError(accountError(err, 'Could not change the link. Try again.')),
  });
  return (
    <section className="k-panel" aria-label="You">
      <div className="ac-head">
        <h3 className="ac-h">You</h3>
      </div>
      <Row label="Name" help="The name you sign in with." id="f-name">
        <span id="f-name" className="ac-value ac-mono">
          {tile.name}
        </span>
      </Row>
      <Row label="Role" help={tile.roleHelp} id="f-role">
        <span id="f-role" className="ac-value">
          {tile.roleLabel}
        </span>
      </Row>
      <Row label="Your Minecraft player" help="Ties your dashboard account to your player on this server." id="f-mc-link" error={error}>
        <select
          id="f-mc-link"
          className="ac-select"
          value={select.value}
          disabled={m.isPending}
          onChange={(e) => {
            const body = mcChange(e.target.value, roster);
            if (body) m.mutate(body);
          }}
        >
          {select.options.map((o) => (
            <option key={o.value} value={o.value}>
              {o.label}
            </option>
          ))}
        </select>
      </Row>
    </section>
  );
}

// ---------- change password ----------

function PasswordForm() {
  const toast = useToast();
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [again, setAgain] = useState('');
  const [problem, setProblem] = useState('');
  const [bad, setBad] = useState<number>(-1);
  const m = useMutation({
    mutationFn: () => changePassword(current, next),
    onSuccess: () => {
      setCurrent('');
      setNext('');
      setAgain('');
      setProblem('');
      setBad(-1);
      toast.show({ id: 'account-pw', text: PASSWORD_DONE });
    },
    onError: (err) => setProblem(accountError(err, 'Password not changed. Try again.')),
  });
  const submit = (e: FormEvent) => {
    e.preventDefault();
    const check = passwordCheck(current, next, again);
    setProblem(check.problem);
    setBad(check.field);
    if (check.ok && !m.isPending) m.mutate();
  };
  const fields: Array<[string, string, string, string, (v: string) => void]> = [
    ['Current password', 'current-password', '', current, setCurrent],
    ['New password', 'new-password', 'At least 8 characters', next, setNext],
    ['Type the new one again', 'new-password', '', again, setAgain],
  ];
  return (
    <section className="k-panel" aria-labelledby="pw-h">
      <form className="ac-pad" onSubmit={submit}>
        <h3 id="pw-h" className="ac-h">
          Change your password
        </h3>
        <div className="ac-fields">
          {fields.map(([label, auto, ph, value, set], i) => (
            <label key={label} className="ac-label">
              {label}
              <input
                className="ac-input"
                type="password"
                autoComplete={auto}
                placeholder={ph || undefined}
                aria-invalid={bad === i}
                value={value}
                onChange={(e) => {
                  set(e.target.value);
                  setProblem('');
                  setBad(-1);
                }}
              />
            </label>
          ))}
        </div>
        <Err text={problem} />
        <p className="ac-after">
          <Button type="submit" small disabled={m.isPending}>
            Change password
          </Button>
        </p>
      </form>
    </section>
  );
}

// ---------- two-step sign-in ----------

function TwoStep({ on }: { on: boolean }) {
  const refresh = useSessionWrite();
  const toast = useToast();
  const [state, dispatch] = useReducer(totpStep, { step: 'idle' } as TotpState);
  const [askPw, setAskPw] = useState(false);
  const [pw, setPw] = useState('');
  const [code, setCode] = useState('');
  const [offPw, setOffPw] = useState('');
  const [offCode, setOffCode] = useState('');
  const [problem, setProblem] = useState('');
  const tag = twoStepTag(on, state.step);

  const start = useMutation({
    mutationFn: () => totpSetup(pw),
    onSuccess: (r) => {
      setPw('');
      setAskPw(false);
      setCode('');
      setProblem('');
      dispatch({ type: 'started', secret: r.secret, qr: r.qr_data_url });
    },
    onError: (err) => setProblem(accountError(err, 'Could not start setup. Try again.')),
  });
  const confirm = useMutation({
    mutationFn: () => totpConfirm(codeDigits(code)),
    onSuccess: (r) => {
      setCode('');
      setProblem('');
      dispatch({ type: 'confirmed', codes: r.recovery_codes });
      refresh();
    },
    onError: (err) => setProblem(confirmError(err)),
  });
  const off = useMutation({
    mutationFn: () => totpDisable(offPw, offCode.trim()),
    onSuccess: () => {
      setOffPw('');
      setOffCode('');
      setProblem('');
      toast.show({ id: 'account-2fa', text: 'Two-step sign-in is off for you.' });
      refresh();
    },
    onError: (err) => setProblem(accountError(err, 'Could not turn it off. Check the password and code.')),
  });

  const cancel = () => {
    setCode('');
    setProblem('');
    dispatch({ type: 'cancel' });
  };

  return (
    <section className="k-panel" aria-labelledby="tfa-h">
      <div className="ac-head">
        <span className="ac-head-main">
          <h3 id="tfa-h" className="ac-h">
            Two-step sign-in
          </h3>
          <Tag tone={tag.tone}>{tag.label}</Tag>
        </span>
      </div>
      <div className="ac-body">
        <p className="ac-para">Asks for a 6-digit code from an app like Google Authenticator or 1Password after your password.</p>

        {state.step === 'idle' && on && (
          <>
            <p className="ac-lead">It is on for you. To turn it off, type your password and a code.</p>
            <form
              className="ac-off"
              onSubmit={(e) => {
                e.preventDefault();
                const p = offProblem(offPw, offCode);
                setProblem(p);
                if (!p && !off.isPending) off.mutate();
              }}
            >
              <label className="ac-label">
                Your password
                <input className="ac-input" type="password" autoComplete="current-password" value={offPw} onChange={(e) => setOffPw(e.target.value)} />
              </label>
              <label className="ac-label">
                Code or recovery code
                <input className="ac-input ac-mono" type="text" inputMode="text" autoCapitalize="characters" autoCorrect="off" spellCheck={false} autoComplete="one-time-code" value={offCode} onChange={(e) => setOffCode(e.target.value)} />
              </label>
              <Button type="submit" kind="ghost" small disabled={off.isPending}>
                Turn off two-step sign-in
              </Button>
            </form>
          </>
        )}

        {state.step === 'idle' && !on && !askPw && (
          <p className="ac-after">
            <Button small onClick={() => setAskPw(true)}>
              Set up two-step sign-in
            </Button>
          </p>
        )}

        {state.step === 'idle' && !on && askPw && (
          <form
            className="ac-off"
            onSubmit={(e) => {
              e.preventDefault();
              if (setupReady(pw, '', false) && !start.isPending) start.mutate();
            }}
          >
            <label className="ac-label">
              Your password
              <input className="ac-input" type="password" autoComplete="current-password" value={pw} onChange={(e) => setPw(e.target.value)} />
            </label>
            <span className="ac-actions">
              <Button type="submit" small disabled={!setupReady(pw, '', false) || start.isPending}>
                Show the code
              </Button>
              <Button
                kind="ghost"
                small
                onClick={() => {
                  setPw('');
                  setProblem('');
                  setAskPw(false);
                }}
              >
                Cancel
              </Button>
            </span>
          </form>
        )}

        {state.step === 'confirm' && (
          <form
            className="ac-setup"
            onSubmit={(e) => {
              e.preventDefault();
              const p = confirmProblem(code);
              setProblem(p);
              if (!p && !confirm.isPending) confirm.mutate();
            }}
          >
            {state.qr && (
              <div className="ac-qr" role="img" aria-label="QR code to scan with your authenticator app">
                <img src={state.qr} alt="" width={140} height={140} />
              </div>
            )}
            <div className="ac-steps">
              <p className="ac-step">1. Scan the code with your authenticator app.</p>
              <p className="ac-key-line">
                Can’t scan it? Type this key instead: <code>{groupKey(state.secret)}</code>
              </p>
              <label className="ac-label">
                2. Type the 6-digit code it shows
                <input
                  className="ac-input ac-code"
                  type="text"
                  inputMode="numeric"
                  maxLength={6}
                  autoComplete="one-time-code"
                  placeholder="123456"
                  value={code}
                  onChange={(e) => {
                    setCode(e.target.value);
                    setProblem('');
                  }}
                />
              </label>
              <div className="ac-actions">
                <Button type="submit" small disabled={confirm.isPending}>
                  Check the code and turn it on
                </Button>
                <Button kind="ghost" small onClick={cancel}>
                  Cancel
                </Button>
              </div>
            </div>
          </form>
        )}

        {state.step === 'codes' && (
          <>
            <p className="ac-on">
              <svg aria-hidden="true" width="18" height="18" viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
                <path d="M4 10.5l4 4 8-9" />
              </svg>
              Two-step sign-in is on.
            </p>
            <p className="ac-para" style={{ marginTop: 6 }}>
              Save these recovery codes somewhere safe. Each one works once if you lose your phone. They are not shown again.
            </p>
            <ul className="ac-codes">
              {state.codes.map((c) => (
                <li key={c}>{c}</li>
              ))}
            </ul>
            <div className="ac-actions ac-actions-after">
              <CopyButton text={state.codes.join(' ')} label="Copy the codes" />
              <Button
                small
                onClick={() => {
                  dispatch({ type: 'saved' });
                  toast.show({ id: 'account-2fa', text: 'Two-step sign-in is on. You will need a code at your next sign-in.' });
                }}
              >
                I saved them
              </Button>
            </div>
          </>
        )}

        <Err text={problem} />
      </div>
    </section>
  );
}

// ---------- the panels the Settings page mounts ----------

function Others({ role }: { role: string | undefined }) {
  const owner = role === 'owner';
  const list = useQuery({ queryKey: KEYS.accounts, queryFn: () => getJson<unknown>('/api/accounts'), enabled: owner, staleTime: 30_000, retry: false });
  const line = othersLine(list.data, role);
  return line ? <p className="ac-note">{line}</p> : null;
}

/** Password, two-step sign-in and the line about the other accounts: the Security section, and the middle of "Your account". */
export function SecurityPanel() {
  const { session } = useSession();
  if (!session) return null;
  return (
    <div className="ac-stack">
      <PasswordForm />
      <TwoStep on={accountTile(session).twoStep} />
      <Others role={session.role} />
    </div>
  );
}

/** The whole "Your account" section: You, then the Security panels, then two quiet links. */
export function AccountPanel() {
  const { session } = useSession();
  if (!session) return null;
  const links = accountLinks(session);
  return (
    <div className="ac-stack">
      <YouPanel session={session} />
      <PasswordForm />
      <TwoStep on={accountTile(session).twoStep} />
      <Others role={session.role} />
      {links.length > 0 && (
        <section className="k-panel" aria-label="More">
          <div className="ac-links">
            {links.map((l) => (
              <a
                key={l.id}
                href={l.href}
                className="ac-quiet"
                onClick={(e) => {
                  e.preventDefault();
                  navigate(l.href);
                }}
              >
                {l.label}
              </a>
            ))}
          </div>
        </section>
      )}
    </div>
  );
}

// ---------- appearance ----------

const ZONE_MODES: Array<{ id: ZoneMode; label: string }> = [
  { id: 'browser', label: 'Browser' },
  { id: 'utc', label: 'UTC' },
  { id: 'zone', label: 'Pick one' },
];

export function AppearancePanel() {
  const { session } = useSession();
  const write = useSessionWrite();
  const savedTheme = themeChoice(session);
  const savedAccent = accentChoice(session);
  const savedFont = fontChoice(session);
  const savedSpacing = spacingChoice(session);
  const savedMotion = motionChoice(session);
  const savedDensity = densityChoice(session);
  const savedZone = session?.ui_timezone ?? '';
  const [theme, setTheme] = useState<ThemeChoice>(savedTheme);
  const [accent, setAccent] = useState<AccentChoice>(savedAccent);
  const [font, setFont] = useState<FontChoice>(savedFont);
  const [spacing, setSpacing] = useState<SpacingChoice>(savedSpacing);
  const [motion, setMotion] = useState<MotionChoice>(savedMotion);
  const [density, setDensity] = useState<DensityChoice>(savedDensity);
  const [mode, setMode] = useState<ZoneMode>(zoneMode(savedZone));
  const [pick, setPick] = useState(savedZone && savedZone !== 'UTC' ? savedZone : '');
  const [problem, setProblem] = useState('');
  const dirty = useRef(false);
  const rollback = useRef({ theme: savedTheme, accent: savedAccent, font: savedFont, spacing: savedSpacing, motion: savedMotion, density: savedDensity });
  rollback.current = { theme: savedTheme, accent: savedAccent, font: savedFont, spacing: savedSpacing, motion: savedMotion, density: savedDensity };

  const m = useMutation({
    mutationFn: saveAppearance,
    onSuccess: (reply) => {
      dirty.current = false;
      setProblem('');
      write((s) => sessionWithAppearance(s, reply));
    },
    onError: (err, body) => {
      dirty.current = false;
      const back = rollback.current;
      if ('timezone' in body) {
        setMode(zoneMode(savedZone));
        setPick(savedZone && savedZone !== 'UTC' ? savedZone : '');
        setProblem(accountError(err, ZONE_SAVE_FAILED));
      } else {
        previewAppearance(back);
        setTheme(back.theme);
        setAccent(back.accent);
        setFont(back.font);
        setSpacing(back.spacing);
        setMotion(back.motion);
        setDensity(back.density);
        setProblem(accountError(err, APPEARANCE_SAVE_FAILED));
      }
    },
  });
  const send = useRef<(zone: string | null) => void>(() => {});
  send.current = (zone) => {
    const body = appearanceBody({ timezone: zone });
    if (body) m.mutate(body);
  };
  const debounce = useRef<ReturnType<typeof zoneDebouncer> | null>(null);
  debounce.current ??= zoneDebouncer((zone) => send.current(zone));

  useEffect(() => {
    if (dirty.current) return;
    setTheme(savedTheme);
    setAccent(savedAccent);
    setFont(savedFont);
    setSpacing(savedSpacing);
    setMotion(savedMotion);
    setDensity(savedDensity);
    setMode(zoneMode(savedZone));
    if (savedZone && savedZone !== 'UTC') setPick(savedZone);
  }, [savedTheme, savedAccent, savedFont, savedSpacing, savedMotion, savedDensity, savedZone]);
  // The live samples need the font files, so they load while this panel is open. No other page loads them.
  useEffect(() => {
    loadFont('atkinson');
    loadFont('opendyslexic');
  }, []);
  useEffect(() => () => debounce.current?.flush(), []);

  const choose = (change: { theme?: ThemeChoice; accent?: AccentChoice; font?: FontChoice; spacing?: SpacingChoice; motion?: MotionChoice; density?: DensityChoice }) => {
    const body = appearanceBody(change);
    if (!body) return;
    setProblem('');
    if (change.theme) setTheme(change.theme);
    if (change.accent) setAccent(change.accent);
    if (change.font) setFont(change.font);
    if (change.spacing) setSpacing(change.spacing);
    if (change.motion) setMotion(change.motion);
    if (change.density) setDensity(change.density);
    previewAppearance(change);
    m.mutate(body);
  };
  const browser = browserZone();
  const zones = useMemo(() => {
    const list = zoneList().filter((z) => z !== 'UTC');
    return savedZone && savedZone !== 'UTC' && !list.includes(savedZone) ? [savedZone, ...list] : list;
  }, [savedZone]);
  const shownZone = pick || zoneForMode('zone', '', browser) || '';

  const ui: AppearanceUi = {
    theme,
    accent,
    font,
    spacing,
    motion,
    density,
    mode,
    zoneModes: ZONE_MODES,
    shownZone,
    zones,
    showing: showingIn(mode, shownZone, browser, new Date()),
    choose,
    chooseMode: (id) => {
      dirty.current = true;
      setMode(id);
      setProblem('');
      const zone = zoneForMode(id, pick, browser);
      if (id === 'zone' && zone) setPick(zone);
      debounce.current?.push(zone);
    },
    choosePick: (zone) => {
      dirty.current = true;
      setPick(zone);
      setProblem('');
      debounce.current?.push(zoneChoice(zone));
    },
  };

  return (
    <div className="ac-stack apd">
      <AppearanceRows ui={ui} />
      <Err text={problem} />
      <p className="ac-note">Saved to your account. The server keeps its records in UTC.</p>
    </div>
  );
}

export default SecurityPanel;
