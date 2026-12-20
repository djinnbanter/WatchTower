/**
 * Mod explainer view-model, shared by Mods > Problems, the Startup page and Issues.
 *
 * The server does the explaining: every `mod_log_errors.entries[]` row (and every
 * `mod_issues.entries[]` row) carries `reason_kind`, `reason`, `verdict` and
 * `reasons[]`. This module only reads those fields into one stable card shape,
 * counts them and groups them. It holds no wording of its own except the fallback
 * labels for rows saved by older versions.
 *
 * Public API (keep stable):
 *   readExplainerCards(rows)     raw rows -> ExplainerCard[] (one per mod, worst first)
 *   mergeExplainerCards(a, b)    fold two cards of one mod into one
 *   explainerSummary(cards, raw) the three header counts
 *   bucketOf(verdict)            'needs' | 'look' | 'safe'
 *   splitByBucket(cards)         { needs, look, safe }
 *   trueFileCount(card)          data files, including the ones beyond the 40 sample cap
 */

export type ExplainerVerdict = 'nothing_to_do' | 'tell_author' | 'fix_this';
export type ExplainerBucket = 'needs' | 'look' | 'safe';

export type ExplainerWith = {
  namespace: string;
  /** Plain mod name, or the raw namespace when the server has no better one. */
  name: string;
  /** Log lines that name this mod. */
  count: number;
};

export type ExplainerReason = {
  kind: string;
  title: string;
  /** Log lines behind this reason. */
  count: number;
  verdict: ExplainerVerdict;
  verdictLabel: string;
  sentence: string;
  with: ExplainerWith[];
};

export type ExplainerDataFile = {
  kind: string;
  file: string;
  missingKind?: string;
  missing?: string;
  missingMod?: boolean;
  part?: string;
  day?: string;
};

export type ExplainerCard = {
  modId: string;
  displayName: string;
  verdict: ExplainerVerdict;
  verdictLabel: string;
  reasonKind: string;
  reasonTitle: string;
  /** The one plain sentence of the lead reason. */
  reason: string;
  /** Log lines behind the whole card. */
  lines: number;
  /** Data files named, including the ones the server dropped from its 40-file sample. */
  files: number;
  /** Every reason of the mod, worst verdict first, then by count. */
  reasons: ExplainerReason[];
  /** The mods the card names, summed over its reasons, biggest first. */
  groups: ExplainerWith[];
  dataFiles: ExplainerDataFile[];
  sampleLines: string[];
  topRecipes: string[];
};

export type ExplainerSummary = {
  mods: number;
  lines: number;
  needsAction: number;
  worthALook: number;
  safeToIgnore: number;
};

const VERDICT_RANK: Record<ExplainerVerdict, number> = {
  fix_this: 0,
  tell_author: 1,
  nothing_to_do: 2,
};

export const VERDICT_FALLBACK_LABEL: Record<ExplainerVerdict, string> = {
  fix_this: 'Fix this',
  tell_author: 'Tell the mod author',
  nothing_to_do: 'Nothing to do',
};

function str(v: unknown): string {
  return typeof v === 'string' ? v.trim() : typeof v === 'number' && Number.isFinite(v) ? String(v) : '';
}

function num(v: unknown): number {
  return typeof v === 'number' && Number.isFinite(v) && v > 0 ? Math.floor(v) : 0;
}

function rec(v: unknown): Record<string, unknown> {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : {};
}

function arr(v: unknown): Record<string, unknown>[] {
  return Array.isArray(v) ? v.map(rec) : [];
}

export function readVerdict(v: unknown): ExplainerVerdict | undefined {
  const s = str(v);
  return s === 'fix_this' || s === 'tell_author' || s === 'nothing_to_do' ? s : undefined;
}

export function bucketOf(verdict: ExplainerVerdict): ExplainerBucket {
  if (verdict === 'fix_this') return 'needs';
  if (verdict === 'tell_author') return 'look';
  return 'safe';
}

function readWith(raw: unknown): ExplainerWith[] {
  return arr(raw)
    .map((w) => ({
      namespace: str(w.namespace),
      name: str(w.name) || str(w.namespace),
      count: num(w.count),
    }))
    .filter((w) => w.name)
    .sort((a, b) => b.count - a.count || a.name.localeCompare(b.name));
}

function readReasons(raw: Record<string, unknown>): ExplainerReason[] {
  return arr(raw.reasons)
    .map((r) => {
      const verdict = readVerdict(r.verdict) ?? 'tell_author';
      return {
        kind: str(r.reason_kind),
        title: str(r.reason_title),
        count: num(r.count),
        verdict,
        verdictLabel: str(r.verdict_label) || VERDICT_FALLBACK_LABEL[verdict],
        sentence: str(r.reason),
        with: readWith(r.with),
      };
    })
    .filter((r) => r.sentence || r.kind)
    .sort((a, b) => VERDICT_RANK[a.verdict] - VERDICT_RANK[b.verdict] || b.count - a.count);
}

function readDataFiles(raw: unknown): ExplainerDataFile[] {
  return arr(raw)
    .map((df) => ({
      kind: str(df.kind) || 'file',
      file: str(df.file),
      ...(str(df.missing_kind) ? { missingKind: str(df.missing_kind) } : {}),
      ...(str(df.missing) ? { missing: str(df.missing) } : {}),
      ...(typeof df.missing_mod === 'boolean' ? { missingMod: df.missing_mod } : {}),
      ...(str(df.part) ? { part: str(df.part) } : {}),
      ...(str(df.day) ? { day: str(df.day) } : {}),
    }))
    .filter((df) => Boolean(df.file));
}

function sumGroups(reasons: ExplainerReason[]): ExplainerWith[] {
  const byKey = new Map<string, ExplainerWith>();
  for (const r of reasons) {
    for (const w of r.with) {
      const key = (w.namespace || w.name).toLowerCase();
      const prev = byKey.get(key);
      if (prev) prev.count += w.count;
      else byKey.set(key, { ...w });
    }
  }
  return [...byKey.values()].sort((a, b) => b.count - a.count || a.name.localeCompare(b.name));
}

/** Data files the card names: the stored sample plus the ones beyond the sample cap. */
export function trueFileCount(card: Pick<ExplainerCard, 'files'>): number {
  return card.files;
}

/**
 * Read one raw row. Rows saved by older versions have no verdict: the dashboard falls back to
 * "worth a look" (or "needs action" when the row is critical) and uses the stored explanation.
 */
export function readExplainerCard(raw: Record<string, unknown>): ExplainerCard | undefined {
  const modId = str(raw.mod_id || raw.id);
  if (!modId) return undefined;
  const reasons = readReasons(raw);
  const legacyVerdict: ExplainerVerdict =
    str(raw.severity).toLowerCase() === 'critical' ? 'fix_this' : 'tell_author';
  const verdict = readVerdict(raw.verdict) ?? reasons[0]?.verdict ?? legacyVerdict;
  const dataFiles = readDataFiles(raw.data_files);
  const sampleLines = [...new Set([...(Array.isArray(raw.sample_lines) ? raw.sample_lines : []).map(str), str(raw.sample_line)])]
    .filter(Boolean)
    .slice(0, 8);
  const reasonText = str(raw.reason) || reasons[0]?.sentence || str(raw.explanation) || str(raw.summary);
  return {
    modId,
    displayName: str(raw.display_name) || modId,
    verdict,
    verdictLabel: str(raw.verdict_label) || VERDICT_FALLBACK_LABEL[verdict],
    reasonKind: str(raw.reason_kind) || reasons[0]?.kind || '',
    reasonTitle: str(raw.reason_title) || reasons[0]?.title || str(raw.category_label),
    reason: reasonText,
    lines: num(raw.total) || reasons.reduce((n, r) => n + r.count, 0),
    files: dataFiles.length + num(raw.data_files_over_count),
    reasons,
    groups: sumGroups(reasons),
    dataFiles,
    sampleLines,
    topRecipes: (Array.isArray(raw.top_recipes) ? raw.top_recipes : []).map(str).filter(Boolean).slice(0, 8),
  };
}

function sortCards(cards: ExplainerCard[]): ExplainerCard[] {
  return cards.sort(
    (a, b) =>
      VERDICT_RANK[a.verdict] - VERDICT_RANK[b.verdict] ||
      b.lines - a.lines ||
      a.displayName.localeCompare(b.displayName),
  );
}

/** Fold two cards of the same mod into one. Reasons add up by kind; the worse verdict leads. */
export function mergeExplainerCards(a: ExplainerCard, b: ExplainerCard): ExplainerCard {
  const lead = VERDICT_RANK[b.verdict] < VERDICT_RANK[a.verdict] ? b : a;
  const byKind = new Map<string, ExplainerReason>();
  for (const r of [...a.reasons, ...b.reasons]) {
    const key = r.kind || r.sentence;
    const prev = byKind.get(key);
    if (!prev) byKind.set(key, { ...r, with: r.with.map((w) => ({ ...w })) });
    else if (r.count > prev.count) byKind.set(key, { ...r, with: r.with.map((w) => ({ ...w })) });
  }
  const reasons = [...byKind.values()].sort(
    (x, y) => VERDICT_RANK[x.verdict] - VERDICT_RANK[y.verdict] || y.count - x.count,
  );
  return {
    ...lead,
    lines: Math.max(a.lines, b.lines),
    files: Math.max(a.files, b.files),
    reasons,
    groups: sumGroups(reasons),
    dataFiles: a.dataFiles.length >= b.dataFiles.length ? a.dataFiles : b.dataFiles,
    sampleLines: [...new Set([...a.sampleLines, ...b.sampleLines])].slice(0, 8),
    topRecipes: [...new Set([...a.topRecipes, ...b.topRecipes])].slice(0, 8),
  };
}

/** Raw rows (from `mod_log_errors.entries`, `facts.optional.mod_log_errors` or `mod_issues.entries`) to cards. */
export function readExplainerCards(rows: unknown): ExplainerCard[] {
  const byId = new Map<string, ExplainerCard>();
  for (const raw of arr(rows)) {
    const card = readExplainerCard(raw);
    if (!card) continue;
    const prev = byId.get(card.modId);
    byId.set(card.modId, prev ? mergeExplainerCards(prev, card) : card);
  }
  return sortCards([...byId.values()]);
}

export function splitByBucket(cards: ExplainerCard[]): Record<ExplainerBucket, ExplainerCard[]> {
  const out: Record<ExplainerBucket, ExplainerCard[]> = { needs: [], look: [], safe: [] };
  for (const c of cards) out[bucketOf(c.verdict)].push(c);
  return out;
}

/**
 * The three header counts. Uses the server's `mod_log_errors.summary` when it has one,
 * and counts the cards when it does not (older rows, or when the page shows a different
 * set of mods than the server counted).
 */
export function explainerSummary(cards: ExplainerCard[], rawSummary?: unknown): ExplainerSummary {
  const s = rec(rawSummary);
  const counted = splitByBucket(cards);
  const hasServer =
    ['needs_action', 'worth_a_look', 'safe_to_ignore'].every((k) => typeof s[k] === 'number') &&
    num(s.mods) === cards.length;
  const lines = cards.reduce((n, c) => n + c.lines, 0);
  if (!hasServer) {
    return {
      mods: cards.length,
      lines,
      needsAction: counted.needs.length,
      worthALook: counted.look.length,
      safeToIgnore: counted.safe.length,
    };
  }
  return {
    mods: num(s.mods) || cards.length,
    lines: num(s.lines) || lines,
    needsAction: num(s.needs_action),
    worthALook: num(s.worth_a_look),
    safeToIgnore: num(s.safe_to_ignore),
  };
}
