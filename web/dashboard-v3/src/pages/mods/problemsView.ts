import {
  VERDICT_FALLBACK_LABEL,
  explainerSummary,
  mergeExplainerCards,
  readExplainerCards,
  splitByBucket,
  type ExplainerBucket,
  type ExplainerCard,
  type ExplainerSummary,
  type ExplainerVerdict,
} from '../../features/modExplainer';
import type { WireOpsCache } from '../../api/wire.gen';
import type { ModProblemItem } from './view';

/** One extra finding on a mod's card that does not come from the log scan. */
export type ProblemNote = {
  id: string;
  /** Plain label for where WatchTower found it. */
  label: string;
  title: string;
  detail: string;
  fixSteps: string[];
  hints: string[];
  docUrl?: string;
};

export type ProblemCard = ExplainerCard & {
  /** Key for the "Mark reviewed" call. Empty when the card has no log data to review. */
  issueKey: string;
  reviewed: boolean;
  /** Advice, config warnings and connector warnings of the same mod. */
  notes: ProblemNote[];
  fixSteps: string[];
  docUrl?: string;
  /** Namespaces the card names (named mods, missing ids, points_at) that are in the installed mod list, with their names. */
  installedNames?: Record<string, string>;
  /** The server's lines per mod the recipes point at (`points_at`, beta.5). Absent from older servers. */
  pointsAt?: PointsAt;
};

/** One `points_at` row of a `mod_log_errors` entry, as the server sends it. */
export type PointsAtRow = NonNullable<NonNullable<WireOpsCache['mod_log_errors']>['entries'][number]['points_at']>[number];

/** `points_at` (most lines first, capped at 50) and `points_at_more`, the lines past the cap. */
export type PointsAt = { rows: PointsAtRow[]; moreLines: number };

/** Read `points_at` from a raw log row. Undefined when the server did not send it. */
export function readPointsAt(raw: unknown): PointsAt | undefined {
  if (!raw || typeof raw !== 'object') return undefined;
  const r = raw as Record<string, unknown>;
  if (!Array.isArray(r.points_at)) return undefined;
  const rows: PointsAtRow[] = [];
  for (const p of r.points_at) {
    if (!p || typeof p !== 'object') continue;
    const o = p as Record<string, unknown>;
    const mod_id = str(o.mod_id);
    const lines = typeof o.lines === 'number' && Number.isFinite(o.lines) ? Math.max(0, Math.round(o.lines)) : 0;
    if (mod_id && lines > 0) rows.push({ mod_id, installed: o.installed === true, lines });
  }
  const more = typeof r.points_at_more === 'number' && Number.isFinite(r.points_at_more) ? Math.max(0, r.points_at_more) : 0;
  if (rows.length === 0 && more === 0) return undefined;
  rows.sort((a, b) => b.lines - a.lines || a.mod_id.localeCompare(b.mod_id));
  return { rows, moreLines: more };
}

/** The server's cap on points_at rows; the rest go into points_at_more. */
const POINTS_AT_CAP = 50;

/**
 * Two points_at of one mod as one: lines summed per mod id, installed if either says so, the extra lines added,
 * most lines first, and the same 50-row cap as the server.
 */
export function mergePointsAt(a: PointsAt, b: PointsAt): PointsAt {
  const byId = new Map<string, PointsAtRow>();
  for (const r of [...a.rows, ...b.rows]) {
    const prev = byId.get(r.mod_id);
    byId.set(r.mod_id, prev ? { mod_id: r.mod_id, installed: prev.installed || r.installed, lines: prev.lines + r.lines } : { ...r });
  }
  const rows = [...byId.values()].sort((x, y) => y.lines - x.lines || x.mod_id.localeCompare(y.mod_id));
  const cut = rows.slice(POINTS_AT_CAP).reduce((n, r) => n + r.lines, 0);
  return { rows: rows.slice(0, POINTS_AT_CAP), moreLines: a.moreLines + b.moreLines + cut };
}

/**
 * points_at per mod from every log row. The cache keeps one row per mod and kind (`mod|top_category`), so a mod
 * can have several rows and they add up. The report and the cache can both send the same row; the later one wins
 * so it is not counted twice.
 */
export function pointsAtByMod(logRows: unknown[]): Map<string, PointsAt> {
  const byRow = new Map<string, { id: string; pa: PointsAt }>();
  for (const raw of logRows) {
    const r = raw as Record<string, unknown>;
    const id = str(r?.mod_id);
    const pa = id ? readPointsAt(raw) : undefined;
    if (pa) byRow.set(`${id}|${str(r.top_category)}`, { id, pa });
  }
  const out = new Map<string, PointsAt>();
  for (const { id, pa } of byRow.values()) {
    const prev = out.get(id);
    out.set(id, prev ? mergePointsAt(prev, pa) : pa);
  }
  return out;
}

export type ProblemRow = {
  modId: string;
  modName: string;
  verdictLabel: string;
  lines: number;
  /** A few words for the one-line row. */
  shortReason: string;
  /** The full card. Its `fixSteps` no longer hold the steps the group shares. */
  detail: ProblemCard;
};

export type ProblemGroup = {
  id: 'needs' | 'worth' | 'safe';
  title: string;
  /** Steps that are the same on every card of the group, shown once above the rows. */
  sharedSteps: string[];
  rows: ProblemRow[];
};

export type ProblemsBoard = {
  summary: ExplainerSummary;
  /** Needs action, Worth a look and Safe to ignore as lists of one-line rows. Empty groups are left out. */
  groups: ProblemGroup[];
  needs: ProblemCard[];
  look: ProblemCard[];
  safe: ProblemCard[];
  reviewed: ProblemCard[];
  /** Cards not marked reviewed. */
  activeCount: number;
};

const NOTE_LABEL: Record<ModProblemItem['source'], string> = {
  recommendation: 'Advice',
  issue: 'Found at start',
  connector: 'Fabric mod on NeoForge',
  config_health: 'Config file',
};

export const PACK_CARD_ID = '__pack';
export const PACK_CARD_NAME = 'Your mod folder';

function str(v: unknown): string {
  return typeof v === 'string' ? v.trim() : '';
}

function severityVerdict(sev: ModProblemItem['severity']): { verdict: ExplainerVerdict; label: string } {
  if (sev === 'critical') return { verdict: 'fix_this', label: VERDICT_FALLBACK_LABEL.fix_this };
  if (sev === 'warning') return { verdict: 'tell_author', label: 'Worth a look' };
  return { verdict: 'nothing_to_do', label: VERDICT_FALLBACK_LABEL.nothing_to_do };
}

function noteOf(p: ModProblemItem): ProblemNote {
  return {
    id: p.id,
    label: NOTE_LABEL[p.source],
    title: p.title,
    detail: p.detail,
    fixSteps: p.fixSteps,
    hints: p.hints,
    ...(p.docUrl ? { docUrl: p.docUrl } : {}),
  };
}

export type ProblemsInput = {
  /** `mod_log_errors.entries` rows from the live cache and from the latest report. */
  logRows: unknown[];
  /** Raw `mod_issues.entries` rows, unresolved only. Rows with a `reason_kind` fold into the mod's reasons. */
  issueRows: unknown[];
  problems: ModProblemItem[];
  serverSummary?: unknown;
  ackedKeys: Set<string>;
  nameById: Map<string, string>;
};

/** The plain title of a log row's kind: `category_title`, or `category_label` from servers older than beta.5. */
export function categoryTitleOf(raw: unknown): string {
  if (!raw || typeof raw !== 'object') return '';
  const r = raw as Record<string, unknown>;
  return str(r.category_title) || str(r.category_label);
}

/** The row with its plain title where the card reader looks for a fallback title. */
export function withCategoryTitle(raw: unknown): unknown {
  if (!raw || typeof raw !== 'object') return raw;
  const title = str((raw as Record<string, unknown>).category_title);
  return title ? { ...(raw as Record<string, unknown>), category_label: title } : raw;
}

/** Merge log errors, mod issues, advice, config and connector warnings into one card per mod. */
export function buildProblemCards(input: ProblemsInput): ProblemCard[] {
  const byId = new Map<string, ExplainerCard>();
  const named = (c: ExplainerCard): ExplainerCard =>
    c.displayName === c.modId && input.nameById.get(c.modId)
      ? { ...c, displayName: input.nameById.get(c.modId)! }
      : c;
  for (const c of readExplainerCards(input.logRows.map(withCategoryTitle))) byId.set(c.modId, named(c));
  const pointsByMod = pointsAtByMod(input.logRows);
  const explained = readExplainerCards(
    input.issueRows.filter((r) => str((r as Record<string, unknown>)?.reason_kind)).map(withCategoryTitle),
  );
  for (const c of explained) {
    const prev = byId.get(c.modId);
    byId.set(c.modId, prev ? mergeExplainerCards(prev, named(c)) : named(c));
  }
  const logIds = new Set(byId.keys());

  const notesByMod = new Map<string, ProblemNote[]>();
  const fixByMod = new Map<string, { steps: string[]; doc?: string }>();
  const severityByMod = new Map<string, ModProblemItem['severity']>();
  const rank = { critical: 0, warning: 1, info: 2 } as const;
  for (const p of input.problems) {
    const id = p.modId || PACK_CARD_ID;
    const hasLog = logIds.has(id);
    if (p.reasonKind) continue;
    if (hasLog && p.source === 'recommendation') {
      const prev = fixByMod.get(id);
      fixByMod.set(id, {
        steps: prev?.steps.length ? prev.steps : p.fixSteps,
        ...(p.docUrl || prev?.doc ? { doc: p.docUrl || prev?.doc } : {}),
      });
      continue;
    }
    const list = notesByMod.get(id) ?? [];
    list.push(noteOf(p));
    notesByMod.set(id, list);
    const prevSev = severityByMod.get(id);
    if (!prevSev || rank[p.severity] < rank[prevSev]) severityByMod.set(id, p.severity);
  }

  const cards: ProblemCard[] = [];
  for (const base of byId.values()) {
    const fix = fixByMod.get(base.modId);
    cards.push(finish(base, notesByMod.get(base.modId) ?? [], fix, input.ackedKeys, input.nameById, pointsByMod.get(base.modId)));
  }
  for (const [id, notes] of notesByMod) {
    if (byId.has(id)) continue;
    const { verdict, label } = severityVerdict(severityByMod.get(id) ?? 'info');
    const lead = notes[0]!;
    const base: ExplainerCard = {
      modId: id,
      displayName: id === PACK_CARD_ID ? PACK_CARD_NAME : input.nameById.get(id) || id,
      verdict,
      verdictLabel: label,
      reasonKind: '',
      reasonTitle: lead.label,
      reason: lead.detail,
      lines: 0,
      files: 0,
      reasons: [],
      groups: [],
      dataFiles: [],
      sampleLines: [],
      topRecipes: [],
    };
    cards.push(finish(base, notes, undefined, input.ackedKeys, input.nameById));
  }

  const order = { fix_this: 0, tell_author: 1, nothing_to_do: 2 } as const;
  return cards.sort(
    (a, b) =>
      order[a.verdict] - order[b.verdict] ||
      b.lines - a.lines ||
      a.displayName.localeCompare(b.displayName),
  );
}

function finish(
  base: ExplainerCard,
  notes: ProblemNote[],
  fix: { steps: string[]; doc?: string } | undefined,
  acked: Set<string>,
  installed: Map<string, string>,
  pointsAt?: PointsAt,
): ProblemCard {
  const reviewable = base.lines > 0 || base.reasons.length > 0;
  const issueKey = reviewable && base.modId !== PACK_CARD_ID ? `mod:${base.modId}` : '';
  const reviewed =
    Boolean(issueKey) && (acked.has(issueKey.toLowerCase()) || acked.has(base.modId.toLowerCase()));
  const docUrl = fix?.doc || notes.find((n) => n.docUrl)?.docUrl;
  const have = new Map([...installed].map(([k, v]) => [k.toLowerCase(), v]));
  const named = new Set<string>();
  for (const r of base.reasons) for (const w of r.with) if (w.namespace) named.add(w.namespace.toLowerCase());
  for (const df of base.dataFiles) if (df.missing?.includes(':')) named.add(df.missing.split(':')[0]!.toLowerCase());
  for (const p of pointsAt?.rows ?? []) named.add(p.mod_id.toLowerCase());
  const installedNames = Object.fromEntries([...named].filter((ns) => have.has(ns)).map((ns) => [ns, have.get(ns)!]));
  return {
    ...base,
    issueKey,
    reviewed,
    notes,
    fixSteps: fix?.steps ?? [],
    ...(docUrl ? { docUrl } : {}),
    installedNames,
    ...(pointsAt ? { pointsAt } : {}),
  };
}

const GROUP_TITLE: Record<ProblemGroup['id'], string> = {
  needs: 'Needs action',
  worth: 'Worth a look',
  safe: 'Safe to ignore',
};

/** Steps every card has, in the order of the first card. Needs two cards or more. */
export function splitSharedSteps(cards: ProblemCard[]): { shared: string[]; cards: ProblemCard[] } {
  if (cards.length < 2) return { shared: [], cards };
  const first = cards[0]!.fixSteps;
  const shared = first.filter((step) => cards.every((c) => c.fixSteps.includes(step)));
  if (shared.length === 0) return { shared: [], cards };
  const drop = new Set(shared);
  return {
    shared,
    cards: cards.map((c) => ({ ...c, fixSteps: c.fixSteps.filter((st) => !drop.has(st)) })),
  };
}

/** The row's few words: the reason title, with the mod count put in when the card names several mods. */
export function shortReasonOf(card: ProblemCard): string {
  if (card.lines <= 0 && card.notes[0]?.title) return card.notes[0].title;
  const title = card.reasonTitle || card.reason;
  const n = card.groups.length;
  if (n > 1 && /\bmods\b/.test(title)) return title.replace(/\bmods\b/, `${n} mods`);
  return title;
}

export function problemRowOf(card: ProblemCard): ProblemRow {
  return {
    modId: card.modId,
    modName: card.displayName,
    verdictLabel: card.verdictLabel,
    lines: card.lines,
    shortReason: shortReasonOf(card),
    detail: card,
  };
}

/** One group per bucket that has cards. Rows sort by log lines, most first. */
export function buildProblemGroups(split: { needs: ProblemCard[]; look: ProblemCard[]; safe: ProblemCard[] }): ProblemGroup[] {
  const defs: Array<[ProblemGroup['id'], ProblemCard[]]> = [
    ['needs', split.needs],
    ['worth', split.look],
    ['safe', split.safe],
  ];
  const out: ProblemGroup[] = [];
  for (const [id, list] of defs) {
    if (list.length === 0) continue;
    const sorted = [...list].sort((a, b) => b.lines - a.lines || a.displayName.localeCompare(b.displayName));
    const { shared, cards } = splitSharedSteps(sorted);
    out.push({ id, title: GROUP_TITLE[id], sharedSteps: shared, rows: cards.map(problemRowOf) });
  }
  return out;
}

export function buildProblemsBoard(input: ProblemsInput): ProblemsBoard {
  const cards = buildProblemCards(input);
  const active = cards.filter((c) => !c.reviewed);
  const split = splitByBucket(active) as Record<ExplainerBucket, ProblemCard[]>;
  return {
    summary: explainerSummary(active, input.serverSummary),
    groups: buildProblemGroups(split),
    needs: split.needs,
    look: split.look,
    safe: split.safe,
    reviewed: cards.filter((c) => c.reviewed),
    activeCount: active.length,
  };
}
