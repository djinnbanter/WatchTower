import type { ExplainerDataFile } from '../../features/modExplainer';
import type { ProblemCard } from './problemsView';

/**
 * The open Problems row: one sentence that says whether the lines are the owner's problem, a table of the mods
 * the recipes point at, then the steps. Ids never run on inside a sentence.
 */

/** A namespaced id such as `create:wheat_flour`. The namespace needs a letter, so times like 09:08 never match. */
const ID_RE = /(?<![\w:/.-])([a-z0-9_.-]*[a-z_][a-z0-9_.-]*):([a-z0-9_][a-z0-9_./-]*[a-z0-9_]|[a-z0-9_])(?![\w:])/g;

/** What may sit between two ids of one list: a comma, "and", "or", or both. */
const JOIN_RE = /^\s*(?:,\s*(?:and\s+|or\s+)?|\s(?:and|or)\s)\s*$/;

/** Stands in for a list of ids in a step. The ids themselves go in the table or the mod list. */
export const ID_PLACEHOLDER = 'the mods named here';

export type SplitStep = {
  /** The step with any run of two or more ids taken out. */
  text: string;
  /** The ids taken out, in order. Empty when the step named one id or none. */
  ids: string[];
};

/** Find every run of two or more ids in a step, take it out and put a short phrase in its place. */
export function splitStepIds(step: string): SplitStep {
  const matches = [...step.matchAll(ID_RE)].map((m) => ({ start: m.index!, end: m.index! + m[0].length, id: m[0] }));
  if (matches.length < 2) return { text: step, ids: [] };
  const runs: Array<{ start: number; end: number; ids: string[] }> = [];
  let cur = { start: matches[0]!.start, end: matches[0]!.end, ids: [matches[0]!.id] };
  for (const m of matches.slice(1)) {
    if (JOIN_RE.test(step.slice(cur.end, m.start))) {
      cur.end = m.end;
      cur.ids.push(m.id);
    } else {
      runs.push(cur);
      cur = { start: m.start, end: m.end, ids: [m.id] };
    }
  }
  runs.push(cur);
  const long = runs.filter((r) => r.ids.length >= 2);
  if (long.length === 0) return { text: step, ids: [] };
  let text = '';
  let at = 0;
  for (const r of long) {
    let start = r.start;
    let end = r.end;
    // Drop the quotes the server put round the list.
    if (/['"\u2018\u201c]$/.test(step.slice(0, start)) && /^['"\u2019\u201d]/.test(step.slice(end))) {
      start -= 1;
      end += 1;
    }
    text += step.slice(at, start) + ID_PLACEHOLDER;
    at = end;
  }
  text += step.slice(at);
  // The server wrote the sentence for one mod; the placeholder names several.
  text = text
    .replace(new RegExp(`${ID_PLACEHOLDER} is\\b`, 'g'), `${ID_PLACEHOLDER} are`)
    .replace(/\badd it or update it\b/g, 'add them or update them')
    .replace(new RegExp(`(${ID_PLACEHOLDER} only if you want) its\\b`, 'g'), '$1 their')
    .replace(new RegExp(`(${ID_PLACEHOLDER} only if this pack should have) it\\b`, 'g'), '$1 them')
    .replace(/\s{2,}/g, ' ')
    .trim();
  return { text, ids: long.flatMap((r) => r.ids) };
}

/** The card's own steps, with id lists taken out. */
export function cleanSteps(steps: string[]): { steps: string[]; ids: string[] } {
  const out: string[] = [];
  const ids: string[] = [];
  for (const s of steps) {
    const split = splitStepIds(s);
    if (split.text) out.push(split.text);
    for (const id of split.ids) if (!ids.includes(id)) ids.push(id);
  }
  return { steps: out, ids };
}

function firstSentence(s: string): string {
  const m = /^(.+?[.!?])(\s|$)/.exec(s.trim());
  return (m ? m[1]! : s.trim()).trim();
}

const VERDICT_LEAD: Record<ProblemCard['verdict'], string> = {
  nothing_to_do: 'Nothing to do. The game skips these files and loads the rest.',
  tell_author: 'Send the lines below to the mod author. The server keeps running meanwhile.',
  fix_this: 'Read the lines below and fix the cause before the next restart.',
};

type LeadInput = Pick<ProblemCard, 'verdict' | 'fixSteps' | 'notes'>;

function leadOf(card: LeadInput): { lead: string; fromStep: boolean } {
  if (card.verdict !== 'nothing_to_do') {
    const steps = cleanSteps(card.fixSteps).steps;
    if (steps[0]) return { lead: firstSentence(steps[0]), fromStep: true };
    const noteStep = card.notes.find((n) => n.fixSteps.length > 0)?.fixSteps[0];
    if (noteStep) return { lead: firstSentence(splitStepIds(noteStep).text), fromStep: false };
  }
  return { lead: VERDICT_LEAD[card.verdict], fromStep: false };
}

/** One sentence of what to do: the first step when the card needs work and has one, else what the verdict means. */
export function leadSentence(card: LeadInput): string {
  return leadOf(card).lead;
}

/** Steps for the numbered list: the card's steps with ids taken out, less the sentence already used as the lead. */
export function stepsAfterLead(card: LeadInput): string[] {
  const { steps } = cleanSteps(card.fixSteps);
  const { lead, fromStep } = leadOf(card);
  if (!fromStep || !steps[0]) return steps;
  const rest = steps[0].trim().slice(lead.length).trim();
  return rest ? [rest, ...steps.slice(1)] : steps.slice(1);
}

export type MissingRow = {
  key: string;
  /** Data file path, or empty when the id came only from a step. */
  file: string;
  /** The id the file asks for, or empty. */
  missing: string;
  /** Plain name of the mod it belongs to. */
  mod: string;
  /** Namespace used to group rows by mod. */
  modKey: string;
  /** True when the server checked and found no mod for the missing id (`missing_mod: false`; true means installed). */
  notInstalled: boolean;
};

const OTHER_KEY = '__other';
export const OTHER_MOD = 'Other mods';

function escapeRe(s: string): string {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/** The mod a data file is about: the id's namespace, or a named mod's namespace inside the file path. */
export function modOfFile(
  df: Pick<ExplainerDataFile, 'file' | 'missing'>,
  card: Pick<ProblemCard, 'modId' | 'groups'>,
): { key: string; name: string } {
  const byNs = new Map(card.groups.map((g) => [g.namespace.toLowerCase(), g.name]));
  const ns = df.missing?.includes(':') ? df.missing.split(':')[0]!.toLowerCase() : '';
  if (ns && ns !== card.modId.toLowerCase()) return { key: ns, name: byNs.get(ns) ?? ns };
  // The mod's own id, so the file is an extra for some other mod: look for that mod's namespace in the path.
  const hay = `${df.file} ${df.missing ?? ''}`.toLowerCase();
  const named = [...card.groups]
    .filter((g) => g.namespace)
    .sort((a, b) => b.namespace.length - a.namespace.length)
    .find((g) => new RegExp(`(^|[/_: ])${escapeRe(g.namespace.toLowerCase())}([/_.: ]|$)`).test(hay));
  if (named) return { key: named.namespace.toLowerCase(), name: named.name };
  if (card.groups.length > 0) return { key: OTHER_KEY, name: OTHER_MOD };
  return ns ? { key: ns, name: byNs.get(ns) ?? ns } : { key: OTHER_KEY, name: OTHER_MOD };
}

/** One row per data file, then one per id a step named that no file covers. */
export function missingRows(card: ProblemCard): MissingRow[] {
  const rows: MissingRow[] = card.dataFiles.map((df, i) => {
    const mod = modOfFile(df, card);
    return {
      key: `f${i}`,
      file: df.file,
      missing: df.missing ?? '',
      mod: mod.name,
      modKey: mod.key,
      notInstalled: df.missingMod === false,
    };
  });
  const seen = new Set(rows.map((r) => r.missing).filter(Boolean));
  for (const id of cleanSteps(card.fixSteps).ids) {
    if (seen.has(id)) continue;
    seen.add(id);
    const mod = modOfFile({ file: '', missing: id }, card);
    rows.push({ key: `s${rows.length}`, file: '', missing: id, mod: mod.name, modKey: mod.key, notInstalled: false });
  }
  return rows;
}

/** Reason kinds whose named mods are, by how the server sorts them, not installed. */
const NOT_INSTALLED_KINDS = new Set(['extras_missing_mod', 'pack_missing_mod']);
/** Reason kinds whose named mod is installed (two installed mods disagree). */
const INSTALLED_KINDS = new Set(['version_mismatch']);

export type PointRow = {
  key: string;
  name: string;
  lines: number;
  /** True installed, false not installed, null when nothing the server sends says. */
  installed: boolean | null;
  /** True when the recipes point at the problem mod's own items. */
  self?: boolean;
  /** The mod id to ask the server for this row's lines. Empty when the row has only a display name. */
  modId: string;
  rows: MissingRow[];
};

/** The server's check on a mod id in /api/mods/log-lines (LogsRoutes MOD_ID). */
const MOD_ID_RE = /^[a-z0-9_.-]{1,64}$/;

/** The id when it passes the server's mod id check, else empty. */
export function asModId(id: string | undefined): string {
  const v = (id ?? '').trim();
  return MOD_ID_RE.test(v) ? v : '';
}

/** Name of the row whose recipes point at the problem mod's own items. */
export const OWN_ITEMS = "This mod's own items";

/**
 * One row per mod the lines point at.
 * From servers that send `points_at`, the rows are exactly that: lines and installed per mod id, named from the
 * installed mod list, then the reason groups, then the id.
 * Older servers fall back to inference. Named mods and their line counts come from `reasons[].with`; whether they are installed comes from the reason
 * kind, then from the installed mod list. Mods that only the kept files' missing ids name get the lines no reason
 * names when there is one of them; the server counts no lines per such mod, so with two or more their line
 * cell stays empty.
 */
export function pointRows(card: ProblemCard): PointRow[] {
  const own = card.modId.toLowerCase();
  const names = card.installedNames ?? {};
  const files = missingRows(card);
  if (card.pointsAt) {
    const groupName = new Map(card.groups.map((g) => [g.namespace.toLowerCase(), g.name]));
    return card.pointsAt.rows.map((p) => {
      const key = p.mod_id.toLowerCase();
      const self = key === own;
      return {
        key,
        modId: asModId(p.mod_id),
        name: self ? OWN_ITEMS : names[key] || groupName.get(key) || p.mod_id,
        lines: p.lines,
        installed: self ? true : p.installed,
        ...(self ? { self } : {}),
        rows: files.filter((f) => f.modKey === key),
      };
    });
  }
  const have = new Set(Object.keys(names));
  const byKey = new Map<string, PointRow>();
  let named = 0;
  for (const r of card.reasons) {
    for (const w of r.with) {
      const key = (w.namespace || w.name).toLowerCase();
      const installed = NOT_INSTALLED_KINDS.has(r.kind) ? false : INSTALLED_KINDS.has(r.kind) ? true : have.has(key) || null;
      const prev = byKey.get(key);
      if (prev) prev.lines += w.count;
      else byKey.set(key, { key, modId: asModId(w.namespace), name: w.name || key, lines: w.count, installed, rows: [] });
      named += w.count;
    }
  }
  // Mods the kept files' missing ids point at that no reason names. The server counts no lines for them, so they
  // share the lines no reason names only when there is exactly one; otherwise their line cell stays empty.
  const unnamed: Array<{ key: string; name: string; installed: boolean | null }> = [];
  for (const f of files) {
    if (byKey.has(f.modKey) || f.modKey === own || f.modKey === OTHER_KEY) continue;
    if (unnamed.some((n) => n.key === f.modKey)) continue;
    const installed = have.has(f.modKey) || filesSayInstalled(card, f.modKey) ? true : f.notInstalled ? false : null;
    unnamed.push({ key: f.modKey, name: names[f.modKey] || f.mod, installed });
  }
  const remainder = Math.max(0, card.lines - named);
  for (const n of unnamed) {
    byKey.set(n.key, { key: n.key, modId: asModId(n.key), name: n.name, lines: unnamed.length === 1 ? remainder : 0, installed: n.installed, rows: [] });
  }
  for (const f of files) byKey.get(f.modKey)?.rows.push(f);
  return [...byKey.values()]
    .filter((r) => r.lines > 0 || r.rows.length > 0)
    .sort((a, b) => b.lines - a.lines || b.rows.length - a.rows.length || a.name.localeCompare(b.name));
}

function filesSayInstalled(card: ProblemCard, ns: string): boolean {
  return card.dataFiles.some((df) => df.missing?.toLowerCase().startsWith(`${ns}:`) && df.missingMod === true);
}

/** The line under the table for lines past the server's 50-row cap. Null when there are none. */
export function moreLine(card: ProblemCard): { label: string; lines: number } | null {
  const lines = card.pointsAt?.moreLines ?? 0;
  if (lines <= 0) return null;
  return { label: `More mods past the first ${card.pointsAt!.rows.length}`, lines };
}

/** Status words for a row of the table. */
export function pointStatus(installed: boolean | null): { text: string; tone: 'safe' | 'author' | 'unknown' } {
  if (installed === false) return { text: 'Not installed, safe', tone: 'safe' };
  if (installed === true) return { text: 'Installed, tell the author', tone: 'author' };
  return { text: 'Not known', tone: 'unknown' };
}

/** The bold lead of the open row: is this my problem? Picked from the lines per mod. */
export function byModLead(card: ProblemCard): string {
  const rows = pointRows(card);
  // Lines where the server counts them; kept files when no row has a line count.
  const weigh = rows.some((r) => r.lines > 0) ? (r: PointRow) => r.lines : (r: PointRow) => r.rows.length;
  const missing = rows.filter((r) => r.installed === false).reduce((n, r) => n + weigh(r), 0);
  const have = rows.filter((r) => r.installed === true).reduce((n, r) => n + weigh(r), 0);
  if (missing > 0 && missing >= have) {
    return have > 0
      ? "Most of these lines come from mods you don't have. Those recipes are skipped and nothing breaks."
      : "These lines come from mods you don't have. Those recipes are skipped and nothing breaks.";
  }
  if (have > 0) return `These recipes need items from mods you have. Tell the ${card.displayName} author.`;
  return leadSentence(card);
}
