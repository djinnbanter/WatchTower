import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react';
import {
  type AccentId,
  type ResolvedTheme,
  type ThemeMode,
  defaultAccent,
  defaultThemeMode,
  isAccentId,
  isThemeMode,
  resolveThemeMode,
} from '@/app/accents';
import { api } from '@/api/client';
import { useSessionStore } from '@/app/session-store';

export type { AccentId, ResolvedTheme, ThemeMode };

export type DensityMode = 'default' | 'compact';

type ThemeContextValue = {
  /** User selected mode: 'light' | 'dark' | 'black' | 'system' */
  themeMode: ThemeMode;
  /** Effective surface theme: 'light' | 'dark' | 'black' */
  resolvedTheme: ResolvedTheme;
  /** Backward compatible alias of resolvedTheme */
  theme: ResolvedTheme;
  /** Selected accent color preset */
  accent: AccentId;
  /** Display density: 'default' | 'compact' */
  density: DensityMode;
  /** CRT scanlines overlay on dark/black themes */
  scanlines: boolean;
  /** Military 24h clock format */
  clock24h: boolean;
  setThemeMode: (mode: ThemeMode) => void;
  setTheme: (mode: ThemeMode) => void;
  setAccent: (accent: AccentId) => void;
  setDensity: (density: DensityMode) => void;
  setScanlines: (enabled: boolean) => void;
  setClock24h: (enabled: boolean) => void;
  toggleTheme: () => void;
};

const ThemeContext = createContext<ThemeContextValue | null>(null);

const THEME_KEY = 'wt-theme';
const ACCENT_KEY = 'wt-accent';
const DENSITY_KEY = 'wt-density';
const SCANLINES_KEY = 'wt-scanlines';
const CLOCK_KEY = 'wt-clock24h';

const CYCLE: ResolvedTheme[] = ['dark', 'black', 'light'];

function prefersDarkMq(): boolean {
  if (typeof window === 'undefined') return true;
  return window.matchMedia('(prefers-color-scheme: dark)').matches;
}

function readStoredThemeMode(): ThemeMode {
  try {
    const saved = localStorage.getItem(THEME_KEY);
    if (isThemeMode(saved)) return saved;
  } catch {
    /* ignore */
  }
  return defaultThemeMode();
}

function readStoredAccent(): AccentId {
  try {
    const saved = localStorage.getItem(ACCENT_KEY);
    if (isAccentId(saved)) return saved;
  } catch {
    /* ignore */
  }
  return defaultAccent();
}

function readStoredDensity(): DensityMode {
  try {
    const saved = localStorage.getItem(DENSITY_KEY);
    if (saved === 'compact' || saved === 'default') return saved;
  } catch {
    /* ignore */
  }
  return 'default';
}

function readStoredScanlines(): boolean {
  try {
    return localStorage.getItem(SCANLINES_KEY) === 'true';
  } catch {
    return false;
  }
}

function readStoredClock24h(): boolean {
  try {
    const saved = localStorage.getItem(CLOCK_KEY);
    return saved !== 'false'; // default to 24h military
  } catch {
    return true;
  }
}

function applyDom(resolved: ResolvedTheme, accent: AccentId, density: DensityMode, scanlines: boolean) {
  if (typeof document === 'undefined') return;
  const root = document.documentElement;
  root.setAttribute('data-theme', resolved);
  root.setAttribute('data-accent', accent);
  root.setAttribute('data-density', density);
  root.setAttribute('data-scanlines', String(scanlines && (resolved === 'dark' || resolved === 'black')));
  root.classList.toggle('dark', resolved === 'dark' || resolved === 'black');
  root.classList.toggle('light', resolved === 'light');
  root.classList.toggle('black', resolved === 'black');
}

export function ThemeProvider({ children }: { children: ReactNode }) {
  const [themeMode, setThemeModeState] = useState<ThemeMode>(() => readStoredThemeMode());
  const [accent, setAccentState] = useState<AccentId>(() => readStoredAccent());
  const [density, setDensityState] = useState<DensityMode>(() => readStoredDensity());
  const [scanlines, setScanlinesState] = useState<boolean>(() => readStoredScanlines());
  const [clock24h, setClock24hState] = useState<boolean>(() => readStoredClock24h());
  const [prefersDark, setPrefersDark] = useState(() => prefersDarkMq());

  const session = useSessionStore((s) => s.session);
  const hydratedFromAccount = useRef(false);
  const saveTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const resolvedTheme = resolveThemeMode(themeMode, prefersDark);
  const authenticated =
    !!session && session.authenticated !== false && session.fully_authenticated !== false;

  useEffect(() => {
    applyDom(resolvedTheme, accent, density, scanlines);
    try {
      localStorage.setItem(THEME_KEY, themeMode);
      localStorage.setItem(ACCENT_KEY, accent);
      localStorage.setItem(DENSITY_KEY, density);
      localStorage.setItem(SCANLINES_KEY, String(scanlines));
      localStorage.setItem(CLOCK_KEY, String(clock24h));
    } catch {
      /* ignore */
    }
  }, [resolvedTheme, accent, density, scanlines, clock24h, themeMode]);

  useEffect(() => {
    const mq = window.matchMedia('(prefers-color-scheme: dark)');
    const onChange = () => setPrefersDark(mq.matches);
    mq.addEventListener('change', onChange);
    return () => mq.removeEventListener('change', onChange);
  }, []);

  // Hydrate from account session if logged in
  useEffect(() => {
    if (!authenticated || !session) {
      hydratedFromAccount.current = false;
      return;
    }
    if (hydratedFromAccount.current) return;

    const accountTheme = typeof session.ui_theme === 'string' ? session.ui_theme : null;
    const accountAccent = typeof session.ui_accent === 'string' ? session.ui_accent : null;
    if (isThemeMode(accountTheme)) setThemeModeState(accountTheme);
    if (isAccentId(accountAccent)) setAccentState(accountAccent);
    hydratedFromAccount.current = true;
  }, [authenticated, session]);

  const scheduleAccountSave = useCallback(
    (mode: ThemeMode, nextAccent: AccentId) => {
      if (!authenticated) return;
      if (saveTimer.current) clearTimeout(saveTimer.current);
      saveTimer.current = setTimeout(() => {
        void api.appearanceSave?.({ theme: mode, accent: nextAccent }).catch(() => {
          /* ignore */
        });
      }, 400);
    },
    [authenticated],
  );

  const setThemeMode = useCallback(
    (mode: ThemeMode) => {
      setThemeModeState(mode);
      scheduleAccountSave(mode, accent);
    },
    [accent, scheduleAccountSave],
  );

  const setAccent = useCallback(
    (next: AccentId) => {
      setAccentState(next);
      scheduleAccountSave(themeMode, next);
    },
    [themeMode, scheduleAccountSave],
  );

  const setDensity = useCallback((next: DensityMode) => setDensityState(next), []);
  const setScanlines = useCallback((next: boolean) => setScanlinesState(next), []);
  const setClock24h = useCallback((next: boolean) => setClock24hState(next), []);

  const toggleTheme = useCallback(() => {
    setThemeModeState((prev) => {
      const currentResolved = resolveThemeMode(prev, prefersDark);
      const next = CYCLE[(CYCLE.indexOf(currentResolved) + 1) % CYCLE.length]!;
      scheduleAccountSave(next, accent);
      return next;
    });
  }, [prefersDark, accent, scheduleAccountSave]);

  const value = useMemo<ThemeContextValue>(
    () => ({
      themeMode,
      resolvedTheme,
      theme: resolvedTheme,
      accent,
      density,
      scanlines,
      clock24h,
      setThemeMode,
      setTheme: setThemeMode,
      setAccent,
      setDensity,
      setScanlines,
      setClock24h,
      toggleTheme,
    }),
    [
      themeMode,
      resolvedTheme,
      accent,
      density,
      scanlines,
      clock24h,
      setThemeMode,
      setAccent,
      setDensity,
      setScanlines,
      setClock24h,
      toggleTheme,
    ],
  );

  return <ThemeContext.Provider value={value}>{children}</ThemeContext.Provider>;
}

export function useTheme() {
  const ctx = useContext(ThemeContext);
  if (!ctx) throw new Error('useTheme must be used within ThemeProvider');
  return ctx;
}
