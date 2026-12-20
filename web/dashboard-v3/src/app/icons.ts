import type { PageId, SettingsPanelId } from './pages';

/**
 * Rail glyphs as path data on a 20 unit grid (stroke 1.75, square caps, drawn by Rail.tsx).
 * The fifteen board pages are copied byte for byte from the desktop boards.
 * startup, mod-tree and kit have no board glyph; those three are drawn here in the same style.
 */
export const PAGE_GLYPHS: Record<PageId, string> = {
  overview: 'M3 3h6v6H3z M11 3h6v6h-6z M3 11h6v6H3z M11 11h6v6h-6z',
  live: 'M2 10h4l2-5 4 10 2-5h4',
  insights: 'M2 17h16 M5 14V9 M10 14V4 M15 14V7',
  startup: 'M10 2.5v7 M5.6 5.4a7 7 0 1 0 8.8 0',
  spark: 'M11.5 2L4.5 11h5l-1 7 7-9h-5z',
  players: 'M10 3a3.5 3.5 0 1 1 0 7a3.5 3.5 0 1 1 0-7z M3 18c0-4 3-6 7-6s7 2 7 6',
  issues: 'M10 3l8 14H2z M10 8v4 M10 14.5v0.5',
  crashes: 'M3 3h14v14H3z M7 7l6 6 M13 7l-6 6',
  logs: 'M3 4h14 M3 8h14 M3 12h10 M3 16h7',
  activity: 'M10 2.5a7.5 7.5 0 1 1 0 15a7.5 7.5 0 1 1 0-15z M10 6v4.5l3 2',
  mods: 'M10 2l8 4-8 4-8-4z M2 10l8 4 8-4 M2 14l8 4 8-4',
  'mod-tree': 'M8 3h4v4H8z M3 13h4v4H3z M13 13h4v4h-4z M10 7v3 M5 13v-3h10v3',
  backups: 'M2 4h16v4H2z M3 8v9h14V8 M8 11h4',
  storage: 'M3 6h14v9H3z M3 11.5h14 M6 13.3h2',
  sources: 'M10 11v7 M7 7.5a4 4 0 0 1 6 0 M4.5 5a7.5 7.5 0 0 1 11 0 M10 9.2a1 1 0 1 1 0 2a1 1 0 1 1 0-2z',
  settings: 'M3 5h14 M3 10h14 M3 15h14 M7 3v4 M13 8v4 M9 13v4',
  support: 'M3 6l7-3 7 3v8l-7 3-7-3z M3 6l7 3 7-3 M10 9v8',
  docs: 'M10 2.5a7.5 7.5 0 1 1 0 15a7.5 7.5 0 1 1 0-15z M7.8 7.6a2.3 2.3 0 1 1 3.2 2.1c-.7.3-1 .8-1 1.5v.6 M10 14.2v.4',
  kit: 'M3 3h14v14H3z M3 8h14 M8 8v9',
};

/**
 * Settings tile glyphs, same 20 unit grid and stroke as PAGE_GLYPHS. Five reuse a page glyph on purpose
 * (General, Monitoring, Backups, Your account, Audit log); the other eight are drawn here.
 */
export const SETTINGS_GLYPHS: Record<SettingsPanelId, string> = {
  general: PAGE_GLYPHS.settings,
  monitoring: PAGE_GLYPHS.live,
  alerts: 'M5 15V8l2-4h6l2 4v7 M3 15h14 M8 18h4',
  integrations: 'M5 6h10v5l-2 3H7l-2-3z M7 2v4 M13 2v4 M10 14v4',
  backups: PAGE_GLYPHS.backups,
  storage: 'M4 5c0-1.5 2.7-2.5 6-2.5s6 1 6 2.5s-2.7 2.5-6 2.5S4 6.5 4 5z M4 5v10c0 1.5 2.7 2.5 6 2.5s6-1 6-2.5V5 M4 10c0 1.5 2.7 2.5 6 2.5s6-1 6-2.5',
  data_kept: 'M3 5h14v4H3z M4 9v8h12V9 M8 12h4',
  internet: 'M10 2.5a7.5 7.5 0 1 1 0 15a7.5 7.5 0 1 1 0-15z M2.5 10h15 M10 2.5c-3 3-3 12 0 15 M10 2.5c3 3 3 12 0 15',
  account: PAGE_GLYPHS.players,
  accounts: 'M7.5 4a3 3 0 1 1 0 6a3 3 0 1 1 0-6z M2 17c0-3.5 2.5-5 5.5-5s5.5 1.5 5.5 5 M14 4.2a3 3 0 0 1 0 5.6 M15 12.3c2 .5 3 2 3 4.7',
  security: 'M10 2l7 3v5c0 4-3 6.5-7 8c-4-1.5-7-4-7-8V5z M7 10l2 2l4-4',
  audit: PAGE_GLYPHS.logs,
  appearance: 'M3 3h14v14H3z M10 3v14 M10 10l7-7 M10 17l7-7',
  about: 'M3 3h14v14H3z M10 9v5 M10 6v.5',
};

/** The Search row at the top of the rail and the search box in the palette: a lens and a handle. */
export const SEARCH_GLYPH = 'M9 3.5a5.5 5.5 0 1 0 0 11a5.5 5.5 0 0 0 0-11z M13 13l4 4';
