import { createElement } from 'react';
import type { ComponentType } from 'react';
import { useSearch } from 'wouter/use-browser-location';

export type PageId =
  | 'overview' | 'live' | 'insights' | 'startup' | 'spark' | 'players'
  | 'issues' | 'crashes' | 'logs' | 'activity'
  | 'mods' | 'mod-tree' | 'backups' | 'storage' | 'sources' | 'settings'
  | 'support' | 'docs' | 'kit';

export type PageGroup = 'Watch' | 'Fix' | 'Server' | 'Help' | 'Footer';

export type PageDef = {
  id: PageId;
  label: string;
  path: string;
  group: PageGroup;
  stage: number;
  load: () => Promise<{ default: ComponentType }>;
};

const PLACEHOLDER_LOADS = new WeakSet<object>();

/** True when the page still loads the Placeholder (no real loader). The rail does not list these. */
export function isPlaceholder(p: PageDef): boolean {
  return PLACEHOLDER_LOADS.has(p.load);
}

function page(id: PageId, label: string, path: string, group: PageGroup, stage: number): PageDef {
  const load = () => import('../pages/Placeholder').then((m) => ({ default: m.placeholderFor(label) }));
  PLACEHOLDER_LOADS.add(load);
  return { id, label, path, group, stage, load };
}

export type SettingsPanelId =
  | 'general' | 'appearance' | 'monitoring' | 'backups' | 'storage' | 'data_kept' | 'internet'
  | 'alerts' | 'security' | 'integrations' | 'accounts' | 'audit' | 'about' | 'account';

const SETTINGS_PANELS: readonly string[] = [
  'general', 'appearance', 'monitoring', 'backups', 'storage', 'data_kept', 'internet',
  'alerts', 'security', 'integrations', 'accounts', 'audit', 'about', 'account',
];

/** Older links for the rulebook block. It now lives in About, so these open About and scroll to it. */
const RULEBOOK_ALIASES: readonly string[] = ['rules', 'rulebook'];

/** The Settings panel from `panel=` (canonical, as v2 and the server write it), else `section=` (older v3 links), else none (the tile grid). */
export function settingsParams(search: string): { panel?: SettingsPanelId; focus?: string } {
  const params = new URLSearchParams(search);
  const known = (v: string | null): SettingsPanelId | undefined => {
    const id = (v ?? '').trim().toLowerCase();
    return SETTINGS_PANELS.includes(id) ? (id as SettingsPanelId) : undefined;
  };
  const alias = [params.get('panel'), params.get('section')].some((v) => RULEBOOK_ALIASES.includes((v ?? '').trim().toLowerCase()));
  const raw = known(params.get('panel')) ?? known(params.get('section'));
  const panel: SettingsPanelId | undefined = alias ? 'about' : raw;
  const focus = params.get('focus')?.trim() || (alias ? 'rulebook' : undefined);
  return { ...(panel ? { panel } : {}), ...(focus ? { focus } : {}) };
}

/** True when the URL asks for the setup wizard (`setup=1` or `tab=wizard`). */
export function setupParams(search: string): { open: boolean } {
  const params = new URLSearchParams(search);
  return { open: params.get('setup') === '1' || (params.get('tab') || '').toLowerCase() === 'wizard' };
}

/** Wiki page from `wiki=`: trimmed, spaces to dashes, anything from # cut, empty means Home. */
export function docsParams(search: string): { wiki: string } {
  const raw = new URLSearchParams(search).get('wiki') ?? '';
  const wiki = raw.split('#')[0].trim().replace(/\s+/g, '-');
  return { wiki: wiki || 'Home' };
}

/** The Settings section named by `panel=` or `section=`, or null for the main Settings page. */
export function sectionForLocation(search: string): string | null {
  return settingsParams(search).panel ?? null;
}

/** Issues view and deep-linked issue key from the URL query string. P1: tools maps to active. */
export function issuesParams(search: string): { view: 'active' | 'reviewed'; issue?: string; hasView: boolean } {
  const params = new URLSearchParams(search);
  const rawView = params.get('view');
  const view = rawView === 'reviewed' ? 'reviewed' : 'active';
  const issue = params.get('issue')?.trim() || undefined;
  return { view, issue, hasView: rawView !== null };
}

/** Crashes view and deep-linked group/file from the URL query string. P6: active/inbox/tools map to review. */
export function crashesParams(search: string): { view: 'review' | 'reviewed'; group?: string; hasView: boolean } {
  const params = new URLSearchParams(search);
  const rawView = params.get('view');
  const view = rawView === 'reviewed' ? 'reviewed' : 'review';
  const group = params.get('group')?.trim() || undefined;
  return { view, group, hasView: rawView !== null };
}

/** Logs file parameter from the URL query string. */
export function logsParams(search: string): { file?: string } {
  const params = new URLSearchParams(search);
  const file = params.get('file')?.trim() || undefined;
  return { file };
}

/** Activity time window range parameter from the URL query string. */
export function activityParams(search: string): { range: '24h' | '7d' | '30d' } {
  const params = new URLSearchParams(search);
  const raw = params.get('range');
  const range = raw === '24h' || raw === '7d' || raw === '30d' ? raw : '7d';
  return { range };
}

export type InsightsView = 'overview' | 'incidents' | 'load' | 'schedule' | 'world' | 'configs' | 'digest';

const INSIGHTS_VIEW_MAP: Record<string, InsightsView> = {
  overview: 'overview',
  incidents: 'incidents',
  load: 'load',
  schedule: 'schedule',
  world: 'world',
  storage: 'world',
  configs: 'configs',
  digest: 'digest',
};

/** Insights tab and lookback window from the URL query string. Maps patterns&panel=X -> X. An old storage view is the Storage page (pageForLocation); here it falls back to World. */
export function insightsParams(search: string): { view: InsightsView; window: '7d' | '30d' } {
  const params = new URLSearchParams(search);
  const rawView = (params.get('view') || '').toLowerCase();
  const rawKey = rawView === 'patterns' ? (params.get('panel') || '').toLowerCase() : rawView;
  const view = INSIGHTS_VIEW_MAP[rawKey] ?? 'overview';
  const window = params.get('window') === '30d' ? '30d' : '7d';
  return { view, window };
}

export type SparkView = 'findings' | 'mods' | 'timeline' | 'world' | 'technical' | 'compare';

const SPARK_VIEW_MAP: Record<string, SparkView> = {
  findings: 'findings',
  overview: 'findings',
  mods: 'mods',
  sources: 'mods',
  calls: 'mods',
  timeline: 'timeline',
  world: 'world',
  map: 'world',
  technical: 'technical',
  compare: 'compare',
};

/** Spark profile path, view, and deep-link filters from the URL query string. Maps legacy v2 views. */
export function sparkParams(search: string): { profile?: string; view: SparkView; finding?: string; source?: string } {
  const params = new URLSearchParams(search);
  const rawView = (params.get('view') || '').toLowerCase();
  const view = SPARK_VIEW_MAP[rawView] ?? 'findings';
  const profile = params.get('profile')?.trim() || undefined;
  const finding = params.get('finding')?.trim() || undefined;
  const source = params.get('source')?.trim() || undefined;
  return { profile, view, finding, source };
}

export type ModsView = 'mods' | 'updates' | 'conflicts' | 'log-errors' | 'changes' | 'configs' | 'modrinth';
export type ModsFilterId = 'all' | 'problems' | 'updates' | 'off' | 'server' | 'client' | 'unknown';
export type ModsSortId = 'name' | 'side' | 'problems' | 'updates';

const MODS_VIEW_MAP: Record<string, ModsView> = {
  '': 'mods',
  overview: 'mods',
  mods: 'mods',
  installed: 'mods',
  'mod-detail': 'mods',
  updates: 'updates',
  'updates-manager': 'updates',
  conflicts: 'conflicts',
  problems: 'conflicts',
  forensics: 'conflicts',
  'log-errors': 'log-errors',
  changes: 'changes',
  configs: 'configs',
  modrinth: 'modrinth',
};

const MODS_FILTER_MAP: Record<string, ModsFilterId> = {
  all: 'all',
  problems: 'problems',
  issues: 'problems',
  updates: 'updates',
  off: 'off',
  disabled: 'off',
  server: 'server',
  client: 'client',
  unknown: 'unknown',
};

/** Mods sub-view, selected mod id, catalog filter, and config panel deep-link from the URL query string. */
export function modsParams(search: string): { view: ModsView; mod?: string; filter: ModsFilterId; panel?: string } {
  const params = new URLSearchParams(search);
  const rawView = (params.get('view') || '').toLowerCase();
  let view: ModsView = MODS_VIEW_MAP[rawView] ?? 'mods';
  const rawFilter = (params.get('filter') || '').toLowerCase();
  const filter: ModsFilterId = MODS_FILTER_MAP[rawFilter] ?? 'all';
  const mod = params.get('mod')?.trim() || undefined;
  const panel = params.get('panel')?.trim() || undefined;
  if (view === 'mods' && filter === 'updates' && !mod) {
    view = 'updates';
  }
  return { view, mod, filter, panel };
}

function loadSettings(): Promise<{ default: ComponentType }> {
  return import('../pages/settings/SettingsPage');
}

const KIT_ENTRY = (): PageDef[] => [
  { ...page('kit', 'Kit', '/kit', 'Server', 1), load: () => import('../pages/KitSheet') },
];

export const PAGES: readonly PageDef[] = [
  { ...page('overview', 'Overview', '/', 'Watch', 3), load: () => import('../pages/overview/OverviewPage') },
  { ...page('live', 'Live', '/live', 'Watch', 5), load: () => import('../pages/live/LivePage') },
  { ...page('insights', 'Insights', '/insights', 'Watch', 5), load: () => import('../pages/insights/InsightsPage') },
  { ...page('startup', 'Startup', '/startup', 'Watch', 5), load: () => import('../pages/startup/StartupPage') },
  { ...page('spark', 'Spark', '/spark', 'Watch', 5), load: () => import('../pages/spark/SparkPage') },
  { ...page('players', 'Players', '/players', 'Watch', 8), load: () => import('../pages/players/PlayersPage') },
  { ...page('issues', 'Issues', '/issues', 'Fix', 3), load: () => import('../pages/issues/IssuesPage') },
  { ...page('crashes', 'Crashes', '/crashes', 'Fix', 4), load: () => import('../pages/crashes/CrashesPage') },
  { ...page('logs', 'Logs', '/logs', 'Fix', 4), load: () => import('../pages/logs/LogsPage') },
  { ...page('activity', 'Activity', '/activity', 'Fix', 4), load: () => import('../pages/activity/ActivityPage') },
  { ...page('mods', 'Mods', '/mods', 'Server', 6), load: () => import('../pages/mods/ModsPage') },
  page('mod-tree', 'Mod tree', '/mods/tree', 'Server', 6),
  { ...page('backups', 'Backups', '/backups', 'Server', 7), load: () => import('../pages/backups/BackupsPage') },
  { ...page('storage', 'Storage', '/storage', 'Server', 7), load: () => import('../pages/storage/StoragePage') },
  { ...page('sources', 'Sources', '/sources', 'Server', 7), load: () => import('../pages/sources/SourcesPage') },
  { ...page('settings', 'Settings', '/settings', 'Server', 7), load: loadSettings },
  { ...page('support', 'Support', '/support', 'Footer', 7), load: () => import('../pages/support/SupportPage') },
  { ...page('docs', 'Docs', '/docs', 'Help', 8), load: () => import('../pages/docs/Docs') },
  ...(typeof import.meta.env !== 'undefined' && import.meta.env.DEV ? KIT_ENTRY() : []),
];

export function pageForPath(path: string): PageId | null {
  const clean = path.length > 1 ? path.replace(/\/+$/, '') : path;
  return PAGES.find((p) => p.path === clean)?.id ?? null;
}

const TAB_ALIASES: Record<string, string> = { session: 'players', help: 'docs', lab: 'overview', wizard: 'overview' };

/** Page for a v2 style query string (`tab=crashes&group=x`). No tab means Overview; an unknown tab gives null. */
export function pageForLocation(search: string): PageId | null {
  const params = new URLSearchParams(search);
  let tab = (params.get('tab') || 'overview').toLowerCase();
  if (params.has('help')) tab = 'docs';
  tab = TAB_ALIASES[tab] ?? tab;
  if (tab === 'mods' && params.get('view') === 'tree') tab = 'mod-tree';
  if (tab === 'insights' && params.get('view')?.toLowerCase() === 'mod-changes') tab = 'activity';
  if (tab === 'insights') {
    const v = (params.get('view') || '').toLowerCase();
    const key = v === 'patterns' ? (params.get('panel') || '').toLowerCase() : v;
    if (key === 'storage') tab = 'storage';
  }
  return PAGES.find((p) => p.id === tab)?.id ?? null;
}

/** Link target in the form the server and v2 use. Stays on the current path, so the jar serves it. */
export function hrefFor(id: PageId, extra: Record<string, string> = {}): string {
  const qs = new URLSearchParams({ tab: id, ...extra }).toString();
  return id === 'overview' && !qs.includes('&') ? '/' : `?${qs}`;
}

const NO_PAGE = '/no-page';

/** The internal path the router matches for a query string. */
export function virtualPath(search: string): string {
  const id = pageForLocation(search);
  return PAGES.find((p) => p.id === id)?.path ?? NO_PAGE;
}

/** Changes when the reader lands on a different page or tab, and stays the same for filters, search terms, windows and selected items. The router scrolls to the top when it changes. */
export function scrollKey(search: string): string {
  const params = new URLSearchParams(search);
  const part = (name: string) => (params.get(name) || '').trim().toLowerCase();
  return [part('tab'), part('view'), part('panel') || part('section'), part('wiki'), part('mtab')].join('|');
}
