// Pure appearance logic. No DOM, no React. The provider (F1-4) applies the result.

export type ThemeChoice = 'dark' | 'black' | 'light' | 'system';
export type ThemeApplied = 'dark' | 'black' | 'light';
export type FontChoice = 'watchtower' | 'system' | 'atkinson' | 'opendyslexic';
export type SpacingChoice = 'normal' | 'roomy';
export type MotionChoice = 'system' | 'reduce';
export type DensityChoice = 'comfortable' | 'compact';
export type AccentChoice = 'amber' | 'signal' | 'teal' | 'violet' | 'rose' | 'green' | 'coral' | 'slate';

export type ThemeRow = {
  id: ThemeChoice;
  label: string;
  /** Sub line as drawn on DeskAccount. */
  sub: string;
  /** Sub line as drawn on DeskSetup. */
  setupSub: string;
  previewBg: string;
  previewCard: string;
  previewInk: string;
};

// Rows and order from DeskAccount const THEMES; setupSub from DeskSetup.
export const THEME_CHOICES: readonly ThemeRow[] = [
  { id: 'dark', label: 'Dark', sub: 'The default', setupSub: 'Slate grey', previewBg: '#121214', previewCard: '#18181B', previewInk: '#F4EFE4' },
  { id: 'black', label: 'Black', sub: 'Pure black, for OLED screens', setupSub: 'For OLED screens', previewBg: '#000000', previewCard: '#0E0E0F', previewInk: '#F4EFE4' },
  { id: 'light', label: 'Light', sub: 'For bright rooms', setupSub: 'Paper white', previewBg: '#F2ECDF', previewCard: '#FFFFFF', previewInk: '#0A0A0B' },
  {
    id: 'system',
    label: 'System',
    sub: 'Follows your computer',
    setupSub: 'Match my computer',
    previewBg: 'linear-gradient(90deg, #121214 50%, #F2ECDF 50%)',
    previewCard: '#18181B',
    previewInk: '#A8A297',
  },
];

export type AccentRow = { id: AccentChoice; label: string; hex: string };

// Rows and order from DeskAccount const ACCENTS.
export const ACCENT_CHOICES: readonly AccentRow[] = [
  { id: 'amber', label: 'Amber', hex: '#F5A524' },
  { id: 'signal', label: 'Signal', hex: '#4C8DFF' },
  { id: 'teal', label: 'Teal', hex: '#2DD4BF' },
  { id: 'violet', label: 'Violet', hex: '#A78BFA' },
  { id: 'rose', label: 'Rose', hex: '#FB7185' },
  { id: 'green', label: 'Green', hex: '#4ADE80' },
  { id: 'coral', label: 'Coral', hex: '#FB923C' },
  { id: 'slate', label: 'Slate', hex: '#94A3B8' },
];

export type FontRow = { id: FontChoice; label: string; sub: string; sample: string };

/** Rows and order of the Font picker. The page swaps --font-body through data-font; see styles/font-choice.css. */
export const FONT_CHOICES: readonly FontRow[] = [
  { id: 'watchtower', label: 'WatchTower', sub: 'The default (Inter)', sample: 'Server healthy, 12 players online.' },
  { id: 'system', label: 'System font', sub: 'Your computer\u2019s own font, nothing downloaded', sample: 'Server healthy, 12 players online.' },
  { id: 'atkinson', label: 'Atkinson Hyperlegible', sub: 'Made for low vision', sample: 'Server healthy, 12 players online.' },
  { id: 'opendyslexic', label: 'OpenDyslexic', sub: 'Made for dyslexia', sample: 'Server healthy, 12 players online.' },
];

export const DEFAULT_FONT: FontChoice = 'watchtower';
export const DEFAULT_SPACING: SpacingChoice = 'normal';
export const DEFAULT_MOTION: MotionChoice = 'system';
export const DEFAULT_DENSITY: DensityChoice = 'comfortable';

export type DisplayRow<T extends string> = { id: T; label: string; sub: string };

/** The three display rows under Font. Each is drawn as a Segmented with a live sample line. */
export const SPACING_CHOICES: ReadonlyArray<DisplayRow<SpacingChoice>> = [
  { id: 'normal', label: 'Normal', sub: 'The default line spacing' },
  { id: 'roomy', label: 'Roomy', sub: 'More air between lines, easier to read' },
];
export const MOTION_CHOICES: ReadonlyArray<DisplayRow<MotionChoice>> = [
  { id: 'system', label: 'Follow my computer', sub: 'Numbers and pages move unless your computer asks for less' },
  { id: 'reduce', label: 'Reduce motion', sub: 'Numbers, pages and bars appear without moving' },
];
export const DENSITY_CHOICES: ReadonlyArray<DisplayRow<DensityChoice>> = [
  { id: 'comfortable', label: 'Comfortable', sub: 'The default row height' },
  { id: 'compact', label: 'Compact', sub: 'Tighter rows in lists and tables' },
];

// Literal id lists keep the label and colour rows out of the first load; a test pins them to the rows.
const THEME_IDS: readonly ThemeChoice[] = ['dark', 'black', 'light', 'system'];
const ACCENT_IDS: readonly AccentChoice[] = ['amber', 'signal', 'teal', 'violet', 'rose', 'green', 'coral', 'slate'];

export function normalizeTheme(raw: unknown): ThemeChoice | undefined {
  return typeof raw === 'string' && (THEME_IDS as readonly string[]).includes(raw) ? (raw as ThemeChoice) : undefined;
}

export function normalizeAccent(raw: unknown): AccentChoice | undefined {
  return typeof raw === 'string' && (ACCENT_IDS as readonly string[]).includes(raw) ? (raw as AccentChoice) : undefined;
}

const FONT_IDS: readonly FontChoice[] = ['watchtower', 'system', 'atkinson', 'opendyslexic'];

export function normalizeFont(raw: unknown): FontChoice | undefined {
  return typeof raw === 'string' && (FONT_IDS as readonly string[]).includes(raw) ? (raw as FontChoice) : undefined;
}

export function normalizeSpacing(raw: unknown): SpacingChoice {
  return raw === 'roomy' ? 'roomy' : DEFAULT_SPACING;
}

export function normalizeMotion(raw: unknown): MotionChoice {
  return raw === 'reduce' ? 'reduce' : DEFAULT_MOTION;
}

export function normalizeDensity(raw: unknown): DensityChoice {
  return raw === 'compact' ? 'compact' : DEFAULT_DENSITY;
}

export function resolveTheme(choice: ThemeChoice, systemPrefersLight: boolean): ThemeApplied {
  if (choice === 'system') return systemPrefersLight ? 'light' : 'dark';
  return choice;
}

type Source = { theme?: unknown; accent?: unknown; font?: unknown; spacing?: unknown; motion?: unknown; density?: unknown } | undefined;

export type Appearance = {
  theme: ThemeChoice;
  accent: AccentChoice;
  font: FontChoice;
  spacing: SpacingChoice;
  motion: MotionChoice;
  density: DensityChoice;
};

/** The three display choices a source holds. A missing or unknown value is the default, so an older server changes nothing. */
function pickDisplay(session: Source, cache: Source): Pick<Appearance, 'spacing' | 'motion' | 'density'> {
  const has = (k: 'spacing' | 'motion' | 'density') => session?.[k] !== undefined;
  return {
    spacing: normalizeSpacing(has('spacing') ? session?.spacing : cache?.spacing),
    motion: normalizeMotion(has('motion') ? session?.motion : cache?.motion),
    density: normalizeDensity(has('density') ? session?.density : cache?.density),
  };
}

export function pickAppearance(input: { session: Source; cache: Source }): Appearance {
  return {
    ...pickDisplay(input.session, input.cache),
    theme: normalizeTheme(input.session?.theme) ?? normalizeTheme(input.cache?.theme) ?? 'dark',
    accent: normalizeAccent(input.session?.accent) ?? normalizeAccent(input.cache?.accent) ?? 'amber',
    font: normalizeFont(input.session?.font) ?? normalizeFont(input.cache?.font) ?? DEFAULT_FONT,
  };
}

export function appearanceAttrs(
  theme: ThemeChoice,
  accent: AccentChoice,
  systemPrefersLight: boolean,
): { 'data-theme': ThemeApplied; 'data-accent': AccentChoice } {
  return { 'data-theme': resolveTheme(theme, systemPrefersLight), 'data-accent': accent };
}

/** The data-font value for <html>. Unknown values fall back to the default. */
export function fontAttr(font: unknown): FontChoice {
  return normalizeFont(font) ?? DEFAULT_FONT;
}

/**
 * Whether the browser cache may be rewritten from a session. A signed in account is complete (a missing field means
 * the default), so it may. A session that is not signed in and names only one of the two fields would mix the new
 * value with the last person's cached one, so it is painted but not stored.
 */
export function shouldPersistAppearance(signedIn: boolean, session: Source): boolean {
  if (signedIn) return true;
  return normalizeTheme(session?.theme) !== undefined && normalizeAccent(session?.accent) !== undefined;
}
