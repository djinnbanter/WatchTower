import { formatBytes } from '../../kit/format';
import type { ModChangeItem, ModHistoryEntry, ModHistoryEntryItem } from './view';

/**
 * View-model for the "Jar changes" card on Mods > Changes. Pure: no React.
 *
 * The server sends `added`, `removed`, `changed` (same mod, new version) and
 * `drift` (same file name, different bytes). A mod updated by swapping the jar
 * by hand can come as one `removed` row plus one `added` row; those are paired
 * here into one Updated row when the jar names share a base name.
 */

export type JarGroupKind = 'updated' | 'added' | 'removed' | 'drift';

export type JarChangeRow = {
  key: string;
  kind: JarGroupKind;
  modId: string;
  name: string;
  /** "1.2.5 to 1.2.6" for an update, the version alone otherwise. */
  versionText: string;
  /** "size 4.4 MB to 4.5 MB", or just the size. Empty when the server sent none. */
  sizeText: string;
  /** Unix seconds of the jar now on disk, 0 when unknown. */
  mtime: number;
  /** File names for the folded "Files" line. */
  files: string[];
  /** Version before and after, for the table. `from` is empty for an added jar, `to` for a removed one. */
  from?: string;
  to?: string;
  sizeFrom?: number;
  sizeTo?: number;
};

export type JarChangeGroup = { kind: JarGroupKind; title: string; rows: JarChangeRow[] };
export type JarChangeChip = { kind: JarGroupKind; label: string; count: number };

export type JarChangesModel = {
  chips: JarChangeChip[];
  groups: JarChangeGroup[];
  total: number;
};

const TITLE: Record<JarGroupKind, string> = {
  updated: 'Updated',
  added: 'Added',
  removed: 'Removed',
  drift: 'Changed in place',
};

const ORDER: JarGroupKind[] = ['updated', 'added', 'removed', 'drift'];

/** "create-1.21.1-6.0.8.jar" and "create-1.21.1-6.1.0.jar" both give "create". */
export function jarBaseName(jar: string): string {
  const noExt = jar.replace(/\.jar(\.disabled)?$/i, '');
  const cut = noExt.search(/[-_+ ]v?\d/i);
  const base = cut > 0 ? noExt.slice(0, cut) : noExt;
  return base.toLowerCase().replace(/[^a-z0-9]+/g, '');
}

function sizeLine(size?: number, prevSize?: number): string {
  if (typeof size !== 'number') return '';
  if (typeof prevSize === 'number' && prevSize !== size) {
    return `size ${formatBytes(prevSize)} to ${formatBytes(size)}`;
  }
  return `size ${formatBytes(size)}`;
}

function versionOf(c: ModChangeItem): string {
  return c.version === 'Not reported' ? '' : c.version;
}

function toRow(c: ModChangeItem, kind: JarGroupKind, idx: number): JarChangeRow {
  const v = versionOf(c);
  const versionText = kind === 'updated' && c.prevVersion && v ? `${c.prevVersion} to ${v}` : v;
  const files = [c.prevJar ? c.prevJar : '', c.jar].filter(Boolean);
  return {
    key: `${kind}-${c.modId || c.jar}-${idx}`,
    kind,
    modId: c.modId,
    name: c.displayName,
    versionText,
    sizeText: sizeLine(c.size, kind === 'updated' ? c.prevSize : undefined),
    mtime: c.mtime ?? 0,
    files: kind === 'updated' || c.prevJar ? files : [c.jar],
    ...(kind === 'updated' && c.prevVersion ? { from: c.prevVersion } : {}),
    ...(kind === 'removed' && v ? { from: v } : {}),
    ...(kind !== 'removed' && v ? { to: v } : {}),
    ...(kind === 'updated' && typeof c.prevSize === 'number' ? { sizeFrom: c.prevSize } : {}),
    ...(typeof c.size === 'number' ? (kind === 'removed' ? { sizeFrom: c.size } : { sizeTo: c.size }) : {}),
  };
}

function samePair(removed: ModChangeItem, added: ModChangeItem): boolean {
  if (removed.modId && added.modId) return removed.modId === added.modId;
  const a = jarBaseName(removed.jar);
  return a !== '' && a === jarBaseName(added.jar);
}

export function buildJarChanges(changes: readonly ModChangeItem[]): JarChangesModel {
  const removed = changes.filter((c) => c.kind === 'removed');
  const added = changes.filter((c) => c.kind === 'added');
  const paired = new Set<ModChangeItem>();
  const merged: ModChangeItem[] = [];
  for (const a of added) {
    const r = removed.find((x) => !paired.has(x) && samePair(x, a));
    if (!r) continue;
    paired.add(r);
    paired.add(a);
    merged.push({
      ...a,
      kind: 'changed',
      changeLabel: 'Updated',
      prevJar: r.jar,
      ...(r.version !== 'Not reported' ? { prevVersion: r.version } : {}),
      ...(typeof r.size === 'number' ? { prevSize: r.size } : {}),
      ...(typeof r.mtime === 'number' ? { prevMtime: r.mtime } : {}),
    });
  }

  const rows: Record<JarGroupKind, JarChangeRow[]> = { updated: [], added: [], removed: [], drift: [] };
  let i = 0;
  const put = (c: ModChangeItem, kind: JarGroupKind) => rows[kind].push(toRow(c, kind, i++));
  for (const c of changes) {
    if (paired.has(c)) continue;
    if (c.kind === 'changed') put(c, 'updated');
    else put(c, c.kind);
  }
  for (const m of merged) put(m, 'updated');

  const byName = (a: JarChangeRow, b: JarChangeRow) => a.name.localeCompare(b.name);
  const groups = ORDER.filter((k) => rows[k].length > 0).map((k) => ({
    kind: k,
    title: TITLE[k],
    rows: rows[k].sort(byName),
  }));
  const chips = groups.map((g) => ({
    kind: g.kind,
    count: g.rows.length,
    label: g.kind === 'added' ? `+${g.rows.length} added` : `${g.rows.length} ${g.title.toLowerCase()}`,
  }));
  return { chips, groups, total: groups.reduce((n, g) => n + g.rows.length, 0) };
}

export type JarChangeFilter = 'all' | 'added' | 'updated' | 'removed' | 'changed';
export type JarChangeSort = 'newest' | 'name';

export type JarChangeTableRow = JarChangeRow & {
  /** Same as `mtime`: the jar's file time, not when the change was noticed. */
  when: number;
};

export const JAR_FILTER_KIND: Record<Exclude<JarChangeFilter, 'all'>, JarGroupKind> = {
  added: 'added',
  updated: 'updated',
  removed: 'removed',
  changed: 'drift',
};

/** One flat list for the Changes table. Pairing of removed and added jars is the same as in the grouped model. */
export function buildJarChangeTable(
  items: readonly ModChangeItem[],
  filter: JarChangeFilter = 'all',
  sort: JarChangeSort = 'newest',
): JarChangeTableRow[] {
  const rows = buildJarChanges(items).groups.flatMap((g) => g.rows);
  const kept = filter === 'all' ? rows : rows.filter((r) => r.kind === JAR_FILTER_KIND[filter]);
  const out = kept.map((r) => ({ ...r, when: r.mtime }));
  out.sort((a, b) =>
    sort === 'name' ? a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }) : b.when - a.when || a.name.localeCompare(b.name),
  );
  return out;
}

/** Tag colour per kind of change (beta.5): added green, updated amber, removed red, changed in place amber but muted. */
export const CHANGE_TONE: Record<JarGroupKind, 'good' | 'needs' | 'serious'> = {
  added: 'good',
  updated: 'needs',
  removed: 'serious',
  drift: 'needs',
};

export function changeTagClass(kind: JarGroupKind): string | undefined {
  return kind === 'drift' ? 'jc-drift' : undefined;
}

export type ModHistorySourceFilter = 'all' | 'watchtower' | 'manual';

export const HISTORY_ITEM_WORD: Record<
  'added' | 'removed' | 'updated' | 'changed_in_place' | 'disabled' | 'enabled' | 'quarantined' | 'restored',
  string
> = {
  added: 'Added',
  removed: 'Removed',
  updated: 'Updated',
  changed_in_place: 'Changed in place',
  disabled: 'Disabled',
  enabled: 'Enabled',
  quarantined: 'Quarantined',
  restored: 'Restored',
};

export const HISTORY_ITEM_TONE: Record<
  'added' | 'removed' | 'updated' | 'changed_in_place' | 'disabled' | 'enabled' | 'quarantined' | 'restored',
  'good' | 'needs' | 'serious' | 'neutral'
> = {
  added: 'good',
  enabled: 'good',
  updated: 'needs',
  changed_in_place: 'needs',
  disabled: 'needs',
  quarantined: 'needs',
  removed: 'serious',
  restored: 'neutral',
};

export function filterModHistory<T extends { source: 'watchtower' | 'manual' }>(
  entries: readonly T[],
  source: ModHistorySourceFilter,
): T[] {
  if (source === 'all') return [...entries];
  return entries.filter((e) => e.source === source);
}

export function modHistorySourceCounts(
  entries: ReadonlyArray<{ source: 'watchtower' | 'manual' }>,
): Record<ModHistorySourceFilter, number> {
  let watchtower = 0;
  let manual = 0;
  for (const e of entries) {
    if (e.source === 'watchtower') watchtower++;
    else manual++;
  }
  return { all: entries.length, watchtower, manual };
}

export function historyRetentionLine(retentionDays: number, maxEntries: number): string {
  if (retentionDays <= 0) {
    return `Kept until full (up to ${maxEntries} entries).`;
  }
  return `Kept for ${retentionDays} ${retentionDays === 1 ? 'day' : 'days'} (up to ${maxEntries} entries).`;
}

export const MOD_HISTORY_INITIAL_ROWS = 25;

export type ModHistoryItemKind = keyof typeof HISTORY_ITEM_WORD;

export type ModHistoryTableRow = {
  key: string;
  at: string;
  source: 'watchtower' | 'manual';
  sourceLabel: string;
  kind: ModHistoryItemKind;
  kindWord: string;
  modId: string;
  displayName: string;
  jarText: string;
  versionText: string;
  sizeText: string;
  undoable: boolean;
  entry: ModHistoryEntry;
  item?: ModHistoryEntryItem;
};

function historyVersionText(item: ModHistoryEntryItem): string {
  const prev = item.prevVersion?.trim() ?? '';
  const next = item.version?.trim() ?? '';
  if (prev && next && prev !== next) {
    return `${prev} → ${next}`;
  }
  return next || prev || '';
}

function historyJarText(item: ModHistoryEntryItem): string {
  const jar = item.jar && item.jar !== 'Not reported' ? item.jar : '';
  const prev = item.prevJar && item.prevJar !== 'Not reported' ? item.prevJar : '';
  if (prev && jar && prev !== jar) {
    return `${prev} → ${jar}`;
  }
  return jar;
}

function historySourceLabel(entry: Pick<ModHistoryEntry, 'source' | 'actor'>): string {
  if (entry.source !== 'watchtower') return 'By hand';
  return entry.actor ? `WatchTower · ${entry.actor}` : 'WatchTower';
}

/**
 * Flatten Mod history entries into table rows for Mods -> Changes.
 * Collapses identical before/after versions (e.g. `1.3.4 -> 1.3.4` on drift rows) into `1.3.4`.
 */
export function buildModHistoryTable(
  entries: readonly ModHistoryEntry[],
  source: ModHistorySourceFilter = 'all',
): ModHistoryTableRow[] {
  const rows: ModHistoryTableRow[] = [];
  for (const entry of filterModHistory(entries, source)) {
    const sourceLabel = historySourceLabel(entry);
    if (entry.items.length === 0) {
      rows.push({
        key: `${entry.id}-summary`,
        at: entry.at,
        source: entry.source,
        sourceLabel,
        kind: 'changed_in_place',
        kindWord: HISTORY_ITEM_WORD.changed_in_place,
        modId: '',
        displayName: entry.summary,
        jarText: '',
        versionText: '',
        sizeText: '-',
        undoable: false,
        entry,
      });
      continue;
    }
    entry.items.forEach((item, idx) => {
      rows.push({
        key: `${entry.id}-${item.modId || item.jar}-${idx}`,
        at: entry.at,
        source: entry.source,
        sourceLabel,
        kind: item.kind,
        kindWord: HISTORY_ITEM_WORD[item.kind],
        modId: item.modId,
        displayName: item.displayName,
        jarText: historyJarText(item),
        versionText: historyVersionText(item),
        sizeText: typeof item.size === 'number' ? formatBytes(item.size) : '-',
        undoable: item.undoable,
        entry,
        item,
      });
    });
  }
  return rows;
}
