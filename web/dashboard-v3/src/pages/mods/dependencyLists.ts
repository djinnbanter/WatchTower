import type { Tone } from '../../kit/Tag';

/** One mod in a dependency list. `badge` overrides the state word where the caller has its own (Updates). */
export type DepRow = {
  id: string;
  name: string;
  version?: string;
  required: boolean;
  /** Logo from the last scan. Set only for an installed mod while Modrinth lookup is on. */
  iconUrl?: string;
  state?: 'ok' | 'out_of_range' | 'not_checked' | 'missing';
  badge?: { label: string; tone: Tone };
};

export type DepEdge = DepRow;

export const DEP_CAP = 8;
export const DEP_SEARCH_OVER = 12;

const STATE_WORD: Record<NonNullable<DepRow['state']>, string> = {
  ok: 'Fits',
  out_of_range: 'Wrong version',
  not_checked: 'Not checked',
  missing: 'Not installed',
};

const STATE_TONE: Record<NonNullable<DepRow['state']>, Tone> = {
  ok: 'good',
  out_of_range: 'serious',
  not_checked: 'neutral',
  missing: 'serious',
};

export function depStateWord(state: NonNullable<DepRow['state']>): string {
  return STATE_WORD[state];
}

export function depStateTone(state: NonNullable<DepRow['state']>): Tone {
  return STATE_TONE[state];
}

export type DependencyListsView = {
  needs: DepRow[];
  neededBy: DepRow[];
  hiddenNeeds: number;
  hiddenNeededBy: number;
  showSearch: boolean;
  headline: string;
};

function sortRows(rows: readonly DepRow[]): DepRow[] {
  return [...rows].sort((a, b) => {
    if (a.required !== b.required) return a.required ? -1 : 1;
    return a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
  });
}

function plural(n: number, one: string, many: string): string {
  return n === 1 ? one : many;
}

function headlineFor(name: string, neededBy: readonly DepRow[]): string {
  const required = neededBy.filter((r) => r.required).length;
  if (neededBy.length === 0) return `No other mod needs ${name}.`;
  if (required > 0) return `Turning ${name} off stops ${required} ${plural(required, 'mod', 'mods')} from loading.`;
  const n = neededBy.length;
  return n === 1
    ? `1 mod works better with ${name} but doesn't need it.`
    : `${n} mods work better with ${name} but don't need it.`;
}

/**
 * Two capped lists for one mod: what it needs and what needs it. First 8 each, required first then by name.
 * The search box only appears once a list is longer than 12.
 */
export function buildDependencyLists(input: {
  modName?: string;
  needs: readonly DepEdge[];
  neededBy: readonly DepEdge[];
  query?: string;
  expanded?: boolean;
}): DependencyListsView {
  const name = input.modName?.trim() || 'this mod';
  const q = (input.query ?? '').trim().toLowerCase();
  const filter = (rows: readonly DepRow[]) => (q ? rows.filter((r) => r.name.toLowerCase().includes(q)) : rows);
  const needsAll = sortRows(filter(input.needs));
  const byAll = sortRows(filter(input.neededBy));
  const cap = (rows: DepRow[]) => (input.expanded ? rows : rows.slice(0, DEP_CAP));
  const needs = cap(needsAll);
  const neededBy = cap(byAll);
  return {
    needs,
    neededBy,
    hiddenNeeds: needsAll.length - needs.length,
    hiddenNeededBy: byAll.length - neededBy.length,
    showSearch: input.needs.length > DEP_SEARCH_OVER || input.neededBy.length > DEP_SEARCH_OVER,
    headline: headlineFor(name, input.neededBy),
  };
}
