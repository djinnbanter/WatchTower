import { useEffect, useSyncExternalStore, type ReactNode } from 'react';
import {
  appearanceAttrs,
  fontAttr,
  normalizeAccent,
  normalizeDensity,
  normalizeFont,
  normalizeMotion,
  normalizeSpacing,
  normalizeTheme,
  pickAppearance,
  shouldPersistAppearance,
  type Appearance,
  type DensityChoice,
  type FontChoice,
  type MotionChoice,
  type SpacingChoice,
  type ThemeChoice,
  type AccentChoice,
} from './appearance';
import { readAppearance, writeAppearance, type StorageLike } from './appearanceCache';
import { loadFont } from './fontLoader';
import { useAuthSession } from './shellData';

type Choice = Appearance;

const LIGHT_QUERY = '(prefers-color-scheme: light)';
let state: Choice = { theme: 'dark', accent: 'amber', font: 'watchtower', spacing: 'normal', motion: 'system', density: 'comfortable' };
const subs = new Set<() => void>();

function store(): StorageLike | undefined {
  try {
    return window.localStorage;
  } catch {
    return undefined;
  }
}

function prefersLight(): boolean {
  return typeof window.matchMedia === 'function' && window.matchMedia(LIGHT_QUERY).matches;
}

// Both attributes are always set: the light accent block needs data-theme and data-accent together.
function paint(): void {
  const attrs = appearanceAttrs(state.theme, state.accent, prefersLight());
  const root = document.documentElement;
  root.setAttribute('data-theme', attrs['data-theme']);
  root.setAttribute('data-accent', attrs['data-accent']);
  root.setAttribute('data-font', fontAttr(state.font));
  root.setAttribute('data-spacing', state.spacing);
  root.setAttribute('data-motion', state.motion);
  root.setAttribute('data-density', state.density);
  loadFont(state.font);
}

function commit(next: Choice, persist: boolean): void {
  const changed =
    next.theme !== state.theme ||
    next.accent !== state.accent ||
    next.font !== state.font ||
    next.spacing !== state.spacing ||
    next.motion !== state.motion ||
    next.density !== state.density;
  state = next;
  paint();
  if (persist) writeAppearance(store(), next);
  if (changed) subs.forEach((f) => f());
}

/** Called from main.tsx before the first render so a returning user sees their theme at once. */
export function applyCachedAppearance(): void {
  commit(pickAppearance({ session: undefined, cache: readAppearance(store()) }), false);
}

/** Shows a choice at once, before the save request returns. Pass the old values to roll back. */
export function previewAppearance(change: {
  theme?: ThemeChoice;
  accent?: AccentChoice;
  font?: FontChoice;
  spacing?: SpacingChoice;
  motion?: MotionChoice;
  density?: DensityChoice;
}): void {
  commit(
    {
      theme: normalizeTheme(change.theme) ?? state.theme,
      accent: normalizeAccent(change.accent) ?? state.accent,
      font: normalizeFont(change.font) ?? state.font,
      spacing: change.spacing !== undefined ? normalizeSpacing(change.spacing) : state.spacing,
      motion: change.motion !== undefined ? normalizeMotion(change.motion) : state.motion,
      density: change.density !== undefined ? normalizeDensity(change.density) : state.density,
    },
    true,
  );
}

const subscribe = (f: () => void) => {
  subs.add(f);
  return () => void subs.delete(f);
};

export function AppearanceProvider({ children }: { children: ReactNode }) {
  const session = useAuthSession().data;
  const sessionTheme = session?.ui_theme;
  const sessionAccent = session?.ui_accent;
  const sessionFont = session?.ui_font;
  // The server sends these three only once it has them; an older server leaves them out and the defaults apply.
  const extra = session as { ui_spacing?: string; ui_motion?: string; ui_density?: string } | undefined;
  const sessionSpacing = extra?.ui_spacing;
  const sessionMotion = extra?.ui_motion;
  const sessionDensity = extra?.ui_density;
  // Once a signed-in account is known, its own choice (or the default) wins over the browser cache,
  // so on a shared browser the previous person's theme does not carry over.
  const signedIn = session?.fully_authenticated === true;
  const theme = useSyncExternalStore(subscribe, () => state.theme);

  useEffect(() => {
    const fromAccount = signedIn || normalizeTheme(sessionTheme) !== undefined || normalizeAccent(sessionAccent) !== undefined || normalizeFont(sessionFont) !== undefined;
    commit(
      pickAppearance({
        session: { theme: sessionTheme, accent: sessionAccent, font: sessionFont, spacing: sessionSpacing, motion: sessionMotion, density: sessionDensity },
        cache: signedIn ? undefined : readAppearance(store()),
      }),
      fromAccount && shouldPersistAppearance(signedIn, { theme: sessionTheme, accent: sessionAccent }),
    );
  }, [signedIn, sessionTheme, sessionAccent, sessionFont, sessionSpacing, sessionMotion, sessionDensity]);

  useEffect(() => {
    if (theme !== 'system' || typeof window.matchMedia !== 'function') return;
    const mq = window.matchMedia(LIGHT_QUERY);
    mq.addEventListener('change', paint);
    return () => mq.removeEventListener('change', paint);
  }, [theme]);

  return <>{children}</>;
}
