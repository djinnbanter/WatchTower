import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { ACCENT_CHOICES, THEME_CHOICES, type AccentChoice, type ThemeChoice } from '../../app/appearance';
import { previewAppearance } from '../../app/AppearanceProvider';
import { Chip } from '../../kit/Chip';
import { Segmented } from '../../kit/Segmented';
import { saveAppearance } from '../../auth/api';
import { SESSION_KEY, useSession } from '../../auth/useSession';
import type { AuthSession } from '../../auth/types';
import {
  APPEARANCE_SAVE_FAILED, ZONE_SAVE_FAILED, accentChoice, accountError, appearanceBody, browserZone, sessionWithAppearance, themeChoice, zoneChoice,
  zoneDebouncer, zoneForMode, zoneList, zoneMode, type ZoneMode,
} from '../settings/accountView';
import { ACCENT_NAMES, LOOK, THEME_NAMES, previewAria } from './setupCopy';
import { Tick } from './SetupRail';
import { previewPalette } from './wizardState';

const LIGHT = '(prefers-color-scheme: light)';
const watchLight = (cb: () => void) => {
  const m = typeof matchMedia === 'function' ? matchMedia(LIGHT) : null;
  m?.addEventListener('change', cb);
  return () => m?.removeEventListener('change', cb);
};
const isLight = () => typeof matchMedia === 'function' && matchMedia(LIGHT).matches;

const MODES: { id: ZoneMode; label: string }[] = [
  { id: 'browser', label: LOOK.zones.browser },
  { id: 'utc', label: LOOK.zones.utc },
  { id: 'zone', label: LOOK.zones.zone },
];

/** Step 2: theme, accent and time zone. Each choice applies at once and saves to the owner's account, as in Settings, Appearance. */
export default function StepLook() {
  const { session } = useSession();
  const qc = useQueryClient();
  const savedTheme = themeChoice(session);
  const savedAccent = accentChoice(session);
  const savedZone = session?.ui_timezone ?? '';
  const [theme, setTheme] = useState<ThemeChoice>(savedTheme);
  const [accent, setAccent] = useState<AccentChoice>(savedAccent);
  const [mode, setMode] = useState<ZoneMode>(zoneMode(savedZone));
  const [pick, setPick] = useState(savedZone && savedZone !== 'UTC' ? savedZone : '');
  const [problem, setProblem] = useState('');
  const dirty = useRef(false);
  const back = useRef({ theme: savedTheme, accent: savedAccent });
  back.current = { theme: savedTheme, accent: savedAccent };

  const m = useMutation({
    mutationFn: saveAppearance,
    onSuccess: (reply) => {
      dirty.current = false;
      setProblem('');
      qc.setQueryData<AuthSession>(SESSION_KEY, (prev) => (prev ? sessionWithAppearance(prev, reply) : prev));
    },
    onError: (err, body) => {
      dirty.current = false;
      if ('timezone' in body) {
        setMode(zoneMode(savedZone));
        setPick(savedZone && savedZone !== 'UTC' ? savedZone : '');
        setProblem(accountError(err, ZONE_SAVE_FAILED));
      } else {
        previewAppearance(back.current);
        setTheme(back.current.theme);
        setAccent(back.current.accent);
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
  debounce.current ??= zoneDebouncer((z) => send.current(z));
  useEffect(() => () => debounce.current?.flush(), []);
  useEffect(() => {
    if (dirty.current) return;
    setTheme(savedTheme);
    setAccent(savedAccent);
    setMode(zoneMode(savedZone));
    if (savedZone && savedZone !== 'UTC') setPick(savedZone);
  }, [savedTheme, savedAccent, savedZone]);

  const choose = (change: { theme?: ThemeChoice; accent?: AccentChoice }) => {
    const body = appearanceBody(change);
    if (!body) return;
    setProblem('');
    if (change.theme) setTheme(change.theme);
    if (change.accent) setAccent(change.accent);
    previewAppearance(change);
    m.mutate(body);
  };
  const browser = browserZone();
  const zones = useMemo(() => {
    const list = zoneList().filter((z) => z !== 'UTC');
    return savedZone && savedZone !== 'UTC' && !list.includes(savedZone) ? [savedZone, ...list] : list;
  }, [savedZone]);
  const shownZone = pick || zoneForMode('zone', '', browser) || '';
  const zoneName = mode === 'utc' ? 'UTC' : mode === 'zone' ? shownZone : browser;
  const light = useSyncExternalStore(watchLight, isLight, () => false);
  const pal = previewPalette(theme, accent, light);

  return (
    <div className="su-look su-enter">
      <div className="su-look-main">
        <fieldset className="su-fs">
          <legend className="su-leg">{LOOK.theme}</legend>
          <div className="su-cards su-cards-2" role="group" aria-label={LOOK.theme}>
            {THEME_CHOICES.map((t) => (
              <button key={t.id} type="button" className="su-card" aria-pressed={theme === t.id} onClick={() => choose({ theme: t.id })}>
                <span className="su-swatch" aria-hidden="true" style={{ background: t.previewBg }}>
                  <i style={{ background: t.previewCard, boxShadow: `inset 0 0 0 1px ${t.previewInk}33` }} />
                  <b style={{ background: t.previewInk }} />
                  <u style={{ background: 'var(--amber)' }} />
                </span>
                <span className="su-theme-name">{THEME_NAMES[t.id]?.[0] ?? t.label}</span>
                <span className="su-card-sub">{THEME_NAMES[t.id]?.[1] ?? t.setupSub}</span>
              </button>
            ))}
          </div>
        </fieldset>
        <fieldset className="su-fs">
          <legend className="su-leg">
            {LOOK.accent} <small>· {ACCENT_NAMES[accent] ?? accent}</small>
          </legend>
          <div className="su-chips" role="group" aria-label={LOOK.accent}>
            {ACCENT_CHOICES.map((a) => (
              <Chip key={a.id} variant="choice" selected={accent === a.id} aria-label={ACCENT_NAMES[a.id] ?? a.label} onClick={() => choose({ accent: a.id })}>
                <i style={{ background: a.hex }} />
              </Chip>
            ))}
          </div>
        </fieldset>
        <fieldset className="su-fs">
          <legend className="su-leg">{LOOK.times}</legend>
          <div className="su-seg">
            <Segmented
              label={LOOK.times}
              items={MODES}
              value={mode}
              onChange={(id) => {
                const z = id as ZoneMode;
                dirty.current = true;
                setMode(z);
                setProblem('');
                const zone = zoneForMode(z, pick, browser);
                if (z === 'zone' && zone) setPick(zone);
                debounce.current?.push(zone);
              }}
            />
          </div>
          {mode === 'zone' ? (
            <label className="su-label">
              {LOOK.zone}
              <select
                className="st-select"
                value={shownZone}
                onChange={(e) => {
                  dirty.current = true;
                  setPick(e.target.value);
                  setProblem('');
                  debounce.current?.push(zoneChoice(e.target.value));
                }}
              >
                {zones.map((z) => (
                  <option key={z} value={z}>
                    {z}
                  </option>
                ))}
              </select>
            </label>
          ) : null}
          {problem ? (
            <p className="st-err" role="alert">
              {problem}
            </p>
          ) : null}
        </fieldset>
      </div>
      <figure className="su-prev">
        <figcaption>{LOOK.preview}</figcaption>
        <div className="su-prev-frame" role="img" aria-label={previewAria(theme, accent)} style={{ background: pal.bg, color: pal.ink }}>
          <div className="su-prev-rail" aria-hidden="true">
            <i style={{ background: pal.accent }} />
            <i style={{ background: pal.ink }} />
            <i style={{ background: pal.ink }} />
            <i style={{ background: pal.ink }} />
          </div>
          <div className="su-prev-body">
            <span className="su-prev-title">{LOOK.sample.title}</span>
            <div className="su-prev-tile" style={{ background: pal.card, borderColor: `${pal.ink}33` }}>
              <span className="su-prev-word" style={{ color: pal.accent }}>
                <Tick />
                {LOOK.sample.word}
              </span>
              <span className="su-prev-small">{LOOK.sample.small}</span>
              <svg width="100%" height="34" viewBox="0 0 200 34" preserveAspectRatio="none" aria-hidden="true">
                <polyline points="0,24 20,22 40,25 60,20 80,21 100,16 120,18 140,12 160,14 180,9 200,11" fill="none" stroke={pal.accent} strokeWidth="2" />
              </svg>
            </div>
            <span className="su-prev-btn" style={{ background: pal.accent }}>
              {LOOK.sample.button}
            </span>
            <span className="su-prev-small">{LOOK.sample.times} {zoneName}</span>
          </div>
        </div>
        <p className="st-note su-prev-note">{theme === 'system' ? LOOK.noteSystem(light) : LOOK.note}</p>
      </figure>
    </div>
  );
}
