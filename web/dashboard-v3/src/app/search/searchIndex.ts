import { hrefFor } from '../pages';
import type { PageId, SettingsPanelId } from '../pages';

/** What the search box can find. Built only from data the dashboard already holds; it never fetches. */
export type SearchKind = 'page' | 'setting' | 'mod' | 'issue' | 'crash' | 'guide';

export type SearchItem = {
  id: string;
  kind: SearchKind;
  title: string;
  /** A short second line: where a result lives, or what it is. */
  hint?: string;
  /** Extra words that find this item but are not shown. */
  keywords: string[];
  href: string;
  /** Settings only: the panel, so the same access check as the Settings page can hide it. */
  panel?: SettingsPanelId;
};

export type SearchInput = {
  pages: ReadonlyArray<{ id: PageId; label: string }>;
  settingsPanels: ReadonlyArray<{ id: SettingsPanelId; title: string; lead?: string }>;
  mods?: ReadonlyArray<{ id: string; name: string }>;
  issues?: ReadonlyArray<{ key: string; title: string; mod?: string }>;
  crashes?: ReadonlyArray<{ id: string; title: string }>;
  wiki: ReadonlyArray<{ slug: string; title: string }>;
};

/** Words a person would type for a setting, beside the panel's own name. */
export const SETTING_KEYWORDS: Record<SettingsPanelId, string[]> = {
  general: ['port', 'dashboard port', 'address', 'update check', 'banner', 'server name'],
  monitoring: ['tps', 'mspt', 'lag', 'poll', 'log scan', 'how often'],
  alerts: ['disk', 'disk full', 'chunk writes', 'warn', 'threshold'],
  integrations: ['spark', 'modrinth', 'profiler'],
  backups: ['backup folder', 'backup path', 'late backup', 'stale', 'restore'],
  storage: ['database', 'sqlite', 'json', 'records'],
  data_kept: ['retention', 'days', 'keep', 'prune', 'history', 'saved files', 'issues', 'charts'],
  internet: ['internet', 'outbound', 'github', 'modrinth', 'rulebook updates', 'offline'],
  account: ['password', 'two-step', '2fa', 'name', 'minecraft player'],
  accounts: ['users', 'people', 'roles', 'invite', 'viewer', 'admin'],
  security: ['password', 'two-step', '2fa', 'sign in', 'login'],
  audit: ['audit', 'history of changes', 'who changed', 'sign-ins'],
  appearance: ['theme', 'dark', 'light', 'black', 'font', 'dyslexic', 'spacing', 'motion', 'density', 'compact'],
  about: ['version', 'update', 'rulebook', 'roll back', 'pin', 'licence', 'source'],
};

export function buildSearchIndex(input: SearchInput): SearchItem[] {
  const out: SearchItem[] = [];
  for (const p of input.pages) out.push({ id: `page:${p.id}`, kind: 'page', title: p.label, keywords: [], href: hrefFor(p.id) });
  for (const s of input.settingsPanels) {
    out.push({
      id: `setting:${s.id}`,
      kind: 'setting',
      title: s.title,
      hint: 'Settings',
      keywords: [...(SETTING_KEYWORDS[s.id] ?? []), ...(s.lead ? [s.lead] : [])],
      href: hrefFor('settings', { panel: s.id }),
      panel: s.id,
    });
  }
  for (const m of input.mods ?? []) out.push({ id: `mod:${m.id}`, kind: 'mod', title: m.name, hint: 'Mod', keywords: [m.id], href: hrefFor('mods', { mod: m.id }) });
  for (const i of input.issues ?? []) out.push({ id: `issue:${i.key}`, kind: 'issue', title: i.title, hint: 'Issue', keywords: i.mod ? [i.mod] : [], href: hrefFor('issues', { issue: i.key }) });
  for (const c of input.crashes ?? []) out.push({ id: `crash:${c.id}`, kind: 'crash', title: c.title, hint: 'Crash', keywords: [], href: hrefFor('crashes', { view: 'review', group: c.id }) });
  for (const g of input.wiki) out.push({ id: `guide:${g.slug}`, kind: 'guide', title: g.title, hint: 'Guide', keywords: [], href: hrefFor('docs', { wiki: g.slug }) });
  return out;
}
