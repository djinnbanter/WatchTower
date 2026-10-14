export type ModsView =
  | 'mods'
  | 'updates'
  | 'conflicts'
  | 'log-errors'
  | 'changes'
  | 'modrinth'
  | 'forensics';

export const MODS_VIEWS = new Set<ModsView>([
  'mods',
  'updates',
  'conflicts',
  'log-errors',
  'changes',
  'modrinth',
  'forensics',
]);

export const MODS_STRIP: { id: ModsView; label: string }[] = [
  { id: 'mods', label: 'Installed Mods' },
  { id: 'updates', label: 'Updates' },
  { id: 'conflicts', label: 'Conflicts' },
  { id: 'log-errors', label: 'Log errors' },
  { id: 'changes', label: 'Changes' },
  { id: 'modrinth', label: 'Modrinth' },
  { id: 'forensics', label: 'Forensics' },
];

export function parseModsView(raw: string | undefined): ModsView {
  const v = String(raw || 'mods').toLowerCase();
  if (v === 'overview' || v === '' || v === 'mods') return 'mods';
  if (v === 'updates-manager') return 'updates';
  if (v === 'mod-detail') return 'mods';
  // Legacy strip id — Mod Tree is now ?tab=mod-tree
  if (v === 'tree') return 'mods';
  if (MODS_VIEWS.has(v as ModsView)) return v as ModsView;
  return 'mods';
}
