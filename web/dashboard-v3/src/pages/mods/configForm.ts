import { numberFromText, numberTextValid, setFieldValueByPath, flattenLeaves, type TomlFormField } from './tomlForm';

/**
 * View-model for the config popup form: names, control types, range and default
 * checks, section cards, search and the Not default filter. No React in here.
 */

export type ControlKind = 'toggle' | 'number' | 'select' | 'text' | 'list';

export type SectionCard = {
  /** Dotted table path, or '' for keys that sit above every table. */
  path: string;
  title: string;
  comment?: string;
  rows: TomlFormField[];
};

/** "maxFireworkIngredients" or "max_firework" becomes "Max firework ingredients". */
export function readableName(key: string): string {
  const spaced = key
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2')
    .replace(/[_\-.]+/g, ' ')
    .trim();
  if (!spaced) return key;
  const words = spaced.split(/\s+/).map((w) => (/^[A-Z0-9]{2,}$/.test(w) ? w : w.toLowerCase()));
  const first = words[0]!;
  words[0] = first.charAt(0).toUpperCase() + first.slice(1);
  return words.join(' ');
}

export function sectionTitle(path: string): string {
  if (!path) return 'General';
  return path
    .split('.')
    .map((p) => {
      const n = readableName(p);
      return n.charAt(0).toUpperCase() + n.slice(1);
    })
    .join(' / ');
}

function unquote(text: string): string {
  const t = text.trim();
  if (t.length >= 2 && ((t.startsWith('"') && t.endsWith('"')) || (t.startsWith("'") && t.endsWith("'")))) {
    return t.slice(1, -1);
  }
  return t;
}

export function selectOptions(leaf: TomlFormField): string[] {
  return (leaf.allowed ?? []).map(unquote);
}

export function controlFor(leaf: TomlFormField): ControlKind {
  if (leaf.kind === 'bool') return 'toggle';
  if (leaf.kind === 'array') return 'list';
  const options = selectOptions(leaf);
  if (leaf.kind === 'integer' || leaf.kind === 'number') {
    const allNumeric = options.length > 1 && options.every((o) => numberTextValid(leaf.kind, o));
    return allNumeric ? 'select' : 'number';
  }
  return options.length > 1 ? 'select' : 'text';
}

/** A sentence for a number outside the file's stated range, or null when it fits. */
export function rangeError(leaf: TomlFormField, text: string): string | null {
  const r = leaf.range;
  if (!r || (r.min === undefined && r.max === undefined)) return null;
  const t = text.trim();
  if (!numberTextValid(leaf.kind, t)) return null;
  const n = Number(numberFromText(leaf.kind, t));
  if (!Number.isFinite(n)) return null;
  const min = r.min !== undefined ? Number(r.min) : undefined;
  const max = r.max !== undefined ? Number(r.max) : undefined;
  const belowMin = min !== undefined && (r.min_open ? n <= min : n < min);
  const aboveMax = max !== undefined && (r.max_open ? n >= max : n > max);
  if (!belowMin && !aboveMax) return null;
  if (min !== undefined && max !== undefined) return `Use a value from ${r.min} to ${r.max}.`;
  if (min !== undefined) return r.min_open ? `Must be more than ${r.min}.` : `Must be at least ${r.min}.`;
  return r.max_open ? `Must be less than ${r.max}.` : `Must be at most ${r.max}.`;
}

/** The default from the file's comment as a typed value, or null when it can't be read. */
export function defaultValue(leaf: TomlFormField): { value: unknown; raw?: string } | null {
  const d = leaf.default?.trim();
  if (!d) return null;
  if (leaf.kind === 'bool') {
    if (d === 'true') return { value: true };
    if (d === 'false') return { value: false };
    return null;
  }
  if (leaf.kind === 'integer' || leaf.kind === 'number') {
    if (!numberTextValid(leaf.kind, d)) return null;
    return { value: numberFromText(leaf.kind, d), raw: d };
  }
  if (leaf.kind === 'array') {
    try {
      const v = JSON.parse(d);
      return Array.isArray(v) ? { value: v } : null;
    } catch {
      return null;
    }
  }
  return { value: unquote(d) };
}

export function differsFromDefault(leaf: TomlFormField): boolean {
  const dv = defaultValue(leaf);
  if (!dv) return false;
  return JSON.stringify(dv.value) !== JSON.stringify(leaf.value);
}

export function resetToDefault(fields: TomlFormField[], path: string): TomlFormField[] {
  const leaf = flattenLeaves(fields).find((l) => l.path === path);
  const dv = leaf ? defaultValue(leaf) : null;
  if (!dv) return fields;
  return setFieldValueByPath(fields, path, dv.value, dv.raw);
}

/** Paths whose value differs from the loaded file, or whose typed number is not a number. */
export function changedPaths(fields: TomlFormField[], initial: TomlFormField[]): Set<string> {
  const before = new Map(flattenLeaves(initial).map((l) => [l.path, l]));
  const out = new Set<string>();
  for (const l of flattenLeaves(fields)) {
    const was = before.get(l.path);
    if (!was || JSON.stringify(was.value) !== JSON.stringify(l.value)) {
      out.add(l.path);
      continue;
    }
    if ((l.kind === 'integer' || l.kind === 'number') && l.raw !== undefined && !numberTextValid(l.kind, l.raw)) {
      out.add(l.path);
    }
  }
  return out;
}

/** Paths whose current value differs from the default written in the file's own comments. */
export function notDefaultPaths(fields: TomlFormField[]): Set<string> {
  const out = new Set<string>();
  for (const l of flattenLeaves(fields)) if (differsFromDefault(l)) out.add(l.path);
  return out;
}

export function buildSections(fields: TomlFormField[]): SectionCard[] {
  const cards: SectionCard[] = [];
  const loose = fields.filter((f) => f.kind !== 'table');
  if (loose.length) cards.push({ path: '', title: sectionTitle(''), rows: loose });
  const walk = (nodes: TomlFormField[]) => {
    for (const n of nodes) {
      if (n.kind !== 'table') continue;
      const kids = n.children ?? [];
      const rows = kids.filter((k) => k.kind !== 'table');
      if (rows.length) {
        cards.push({ path: n.path, title: sectionTitle(n.path), ...(n.comment ? { comment: n.comment } : {}), rows });
      }
      walk(kids);
    }
  };
  walk(fields);
  return cards;
}

function compact(s: string): string {
  return s.toLowerCase().replace(/[^a-z0-9]+/g, '');
}

function matches(haystack: string, query: string): boolean {
  const q = query.trim().toLowerCase();
  if (!q) return true;
  return haystack.toLowerCase().includes(q) || compact(haystack).includes(compact(q));
}

export type SectionFilter = { query: string; notDefaultOnly: boolean; notDefault: Set<string> };

export function filterSections(cards: SectionCard[], f: SectionFilter): SectionCard[] {
  const out: SectionCard[] = [];
  for (const card of cards) {
    const cardHit = matches(`${card.title} ${card.path} ${card.comment ?? ''}`, f.query);
    const rows = card.rows.filter((r) => {
      if (f.notDefaultOnly && !f.notDefault.has(r.path)) return false;
      if (cardHit && f.query.trim()) return true;
      return matches(`${readableName(r.key)} ${r.key} ${r.path} ${r.comment ?? ''}`, f.query);
    });
    if (rows.length) out.push({ ...card, rows });
  }
  return out;
}
