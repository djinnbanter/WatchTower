import type { PageId } from './nav';

export type NavGroup = 'Monitor' | 'Triage' | 'Ops' | 'System' | 'Lab';

export type DeskNavItem = {
  id: PageId;
  label: string;
  group: NavGroup;
  ready: boolean;
};

export const NAV_GROUPS: readonly NavGroup[] = ['Monitor', 'Triage', 'Ops', 'System', 'Lab'];

export const DESK_NAV: readonly DeskNavItem[] = [
  { id: 'overview', label: 'Overview', group: 'Monitor', ready: true },
  { id: 'live', label: 'Live', group: 'Monitor', ready: true },
  { id: 'insights', label: 'Insights', group: 'Monitor', ready: true },
  { id: 'session', label: 'Session', group: 'Monitor', ready: true },
  { id: 'startup', label: 'Startup', group: 'Monitor', ready: true },
  { id: 'issues', label: 'Issues', group: 'Triage', ready: true },
  { id: 'crashes', label: 'Crashes', group: 'Triage', ready: true },
  { id: 'spark', label: 'Spark', group: 'Triage', ready: true },
  { id: 'logs', label: 'Logs', group: 'Triage', ready: true },
  { id: 'mods', label: 'Mods', group: 'Ops', ready: true },
  { id: 'mod-tree', label: 'Mod Tree', group: 'Ops', ready: true },
  { id: 'backups', label: 'Backups', group: 'Ops', ready: true },
  { id: 'activity', label: 'Activity', group: 'Ops', ready: true },
  { id: 'sources', label: 'Sources', group: 'Ops', ready: true },
  { id: 'docs', label: 'Docs', group: 'System', ready: true },
  { id: 'roadmap', label: 'Roadmap', group: 'System', ready: true },
  { id: 'settings', label: 'Settings', group: 'System', ready: true },
  { id: 'kit', label: 'Kit', group: 'Lab', ready: true },
];

export function deskNav(dev: boolean): readonly DeskNavItem[] {
  if (dev) return DESK_NAV;
  return DESK_NAV.filter((item) => item.id !== 'kit');
}

export function implementedPages(dev: boolean): PageId[] {
  return deskNav(dev).map((item) => item.id);
}
