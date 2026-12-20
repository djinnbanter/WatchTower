import type { WireOpsCache } from '../../api/wire.gen';
import { readExplainerCards } from '../../features/modExplainer';
import type { ExplainerCard } from '../../features/modExplainer';

/**
 * Startup warnings by mod (B2).
 *
 * The server sends complete per-mod totals in `startup_profile.warning_mods[]` and the
 * verdict for each mod in `mod_log_errors.entries[]` (read through the shared mod explainer).
 * This file joins the two on `mod_id` and words the top line. The 24 raw sample lines stay
 * under "Technical details".
 *
 * An older server sends no `warning_mods`. Then `mode` is 'samples' and the page keeps the
 * old list of sample lines with an honest note.
 */

type Profile = NonNullable<WireOpsCache['startup_profile']>;
type ModLog = WireOpsCache['mod_log_errors'];

export type StartupCardBucket = 'needs' | 'look' | 'unchecked' | 'safe';

export type StartupCardGroup = { name: string; countText: string };

export type StartupModCard = {
  modId: string;
  name: string;
  count: number;
  /** "246 warnings" */
  countText: string;
  /** "246 loot tables" or "3 recipes, 1 loot table" */
  kindText: string;
  bucket: StartupCardBucket;
  verdictLabel: string;
  tone: 'serious' | 'needs' | 'neutral' | 'ink';
  reason: string;
  /** What the lines name, biggest first, at most GROUP_CAP. */
  groups: StartupCardGroup[];
  moreGroups: number;
  /** Raw lines for this mod: the mod log's own samples, then startup samples that name the mod. */
  techLines: string[];
  /** Lines the log holds for this mod that techLines does not show. 0 when all are shown. */
  moreLines: number;
  /** "The first 3 of 6 lines", or null when every line is shown or none is. */
  moreLabel: string | null;
};

export type StartupWarningCards = {
  mode: 'mods' | 'samples';
  topLine: string;
  needs: StartupModCard[];
  look: StartupModCard[];
  unchecked: StartupModCard[];
  safe: StartupModCard[];
  safeTitle: string;
  safeNote: string;
  /** Under the sample list: how many of the total lines are listed. */
  sampleNote: string | null;
};

const GROUP_CAP = 6;
const TECH_CAP = 10;

const KIND_NOUN: Record<string, [string, string]> = {
  loot_parse: ['loot table', 'loot tables'],
  recipe_parse: ['recipe', 'recipes'],
  client_on_server: ['client-only line', 'client-only lines'],
  registry_missing: ['missing registry entry', 'missing registry entries'],
};

const SPECIAL_NAMES: Record<string, string> = {
  client_noise: 'Client-only code',
  unknown: 'Unknown mod',
};

function plural(n: number, one: string, many: string): string {
  return `${n.toLocaleString('en-GB')} ${n === 1 ? one : many}`;
}

function kindNoun(id: string, n: number): string {
  const pair = KIND_NOUN[id];
  if (pair) return plural(n, pair[0], pair[1]);
  const name = id.replace(/_/g, ' ');
  return `${n.toLocaleString('en-GB')} ${name}`;
}

function posInt(v: unknown): number {
  return typeof v === 'number' && Number.isFinite(v) && v > 0 ? Math.round(v) : 0;
}

type RawMod = { modId: string; total: number; byKind: Array<[string, number]> };

function readWarningMods(profile: Profile | null | undefined): RawMod[] | null {
  const raw = profile?.warning_mods;
  if (!Array.isArray(raw) || raw.length === 0) return null;
  const out: RawMod[] = [];
  for (const m of raw) {
    const modId = typeof m?.mod_id === 'string' ? m.mod_id.trim() : '';
    const total = posInt(m?.total);
    if (!modId || total === 0) continue;
    const byKind = Object.entries(m?.by_kind ?? {})
      .map(([k, v]) => [k, posInt(v)] as [string, number])
      .filter(([, v]) => v > 0)
      .sort((a, b) => b[1] - a[1]);
    out.push({ modId, total, byKind });
  }
  return out.length > 0 ? out.sort((a, b) => b.total - a.total || a.modId.localeCompare(b.modId)) : null;
}

function mentions(line: string, modId: string): boolean {
  const esc = modId.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return new RegExp(`(^|[^a-z0-9_])${esc}[:/]`, 'i').test(line);
}

function bucketFor(card: ExplainerCard | undefined): StartupCardBucket {
  if (!card) return 'unchecked';
  if (card.verdict === 'fix_this') return 'needs';
  if (card.verdict === 'tell_author') return 'look';
  return 'safe';
}

const TONE: Record<StartupCardBucket, StartupModCard['tone']> = {
  needs: 'serious',
  look: 'needs',
  unchecked: 'neutral',
  safe: 'neutral',
};

export function buildModCard(raw: RawMod, explainer: ExplainerCard | undefined, startupSamples: string[]): StartupModCard {
  const bucket = bucketFor(explainer);
  const groups = (explainer?.groups ?? []).map((g) => ({ name: g.name, countText: plural(g.count, 'line', 'lines') }));
  const own = explainer?.sampleLines ?? [];
  const named = startupSamples.filter((l) => mentions(l, raw.modId));
  const techLines = [...new Set([...own, ...named])].slice(0, TECH_CAP);
  const moreLines = Math.max(0, raw.total - techLines.length);
  return {
    modId: raw.modId,
    name: explainer?.displayName ?? SPECIAL_NAMES[raw.modId] ?? raw.modId,
    count: raw.total,
    countText: plural(raw.total, 'warning', 'warnings'),
    kindText: raw.byKind.map(([k, n]) => kindNoun(k, n)).join(', '),
    bucket,
    verdictLabel: explainer ? explainer.verdictLabel : 'Not checked yet',
    tone: TONE[bucket],
    reason:
      explainer?.reason ||
      'WatchTower has no plain explanation for this mod yet. The raw lines are under Technical details.',
    groups: groups.slice(0, GROUP_CAP),
    moreGroups: Math.max(0, groups.length - GROUP_CAP),
    techLines,
    moreLines,
    moreLabel: moreLines > 0 && techLines.length > 0 ? `The first ${techLines.length} of ${raw.total.toLocaleString('en-GB')} lines` : null,
  };
}

/** The See all button shows for owner and admin accounts, and only when the card holds lines it does not list. */
export function showSeeAll(card: Pick<StartupModCard, 'moreLines'>, role: string | undefined): boolean {
  const r = (role ?? '').trim().toLowerCase();
  return card.moreLines > 0 && (r === 'owner' || r === 'admin');
}

export function topLineFor(events: number, modCount: number, counts: Record<StartupCardBucket, number>): string {
  if (events === 0) return 'No warnings were logged during this start.';
  const head = `${events.toLocaleString('en-GB')} ${events === 1 ? 'warning' : 'warnings'} from ${modCount} ${modCount === 1 ? 'mod' : 'mods'}`;
  // Two groups on the top line: what needs a look and what is safe. Mod-author and not-checked mods are in the cards.
  const pieces: string[] = [];
  if (counts.needs > 0) pieces.push(counts.needs === 1 ? '1 needs a look' : `${counts.needs} need a look`);
  if (counts.safe > 0) pieces.push(counts.safe === 1 ? '1 is safe to ignore' : `${counts.safe} are safe to ignore`);
  if (pieces.length === 0) pieces.push('the details are below');
  return `${head}: ${pieces.join(', ')}.`;
}

export function buildWarningCards(input: {
  profile: Profile | null | undefined;
  modLog: ModLog | undefined;
  /** Count the server reports for the whole boot, or the best count the page could make. */
  events: number;
  /** Sample lines the profile kept (capped by the server). */
  samples: string[];
}): StartupWarningCards {
  const { profile, modLog, events, samples } = input;
  const mods = readWarningMods(profile);
  const empty = { needs: [], look: [], unchecked: [], safe: [] } as Record<StartupCardBucket, StartupModCard[]>;

  if (!mods) {
    const capped = samples.length > 0 && events > samples.length;
    return {
      mode: 'samples',
      topLine:
        events === 0
          ? 'No warnings were logged during this start.'
          : capped
            ? `${events.toLocaleString('en-GB')} warnings logged. This server did not send totals per mod, so only the first ${samples.length} lines are listed.`
            : `${events.toLocaleString('en-GB')} ${events === 1 ? 'warning' : 'warnings'} logged.`,
      ...empty,
      safeTitle: '',
      safeNote: '',
      sampleNote: null,
    };
  }

  const explainers = new Map(readExplainerCards(modLog?.entries).map((c) => [c.modId, c]));
  const cards = mods.map((m) => buildModCard(m, explainers.get(m.modId), samples));
  const by = { ...empty };
  for (const c of cards) by[c.bucket].push(c);

  const fromServer = posInt(profile?.warning_mod_count);
  const modCount = Math.max(fromServer, mods.length);
  const unlisted = Math.max(0, modCount - mods.length);
  const counts = { needs: by.needs.length, look: by.look.length, unchecked: by.unchecked.length + unlisted, safe: by.safe.length };
  const safeLines = by.safe.reduce((n, c) => n + c.count, 0);
  const listed = cards.reduce((n, c) => n + c.count, 0);
  const total = Math.max(events, listed);

  return {
    mode: 'mods',
    topLine: topLineFor(total, modCount, counts),
    ...by,
    safeTitle: `Safe to ignore, ${plural(by.safe.length, 'mod', 'mods')}`,
    safeNote: plural(safeLines, 'warning', 'warnings'),
    sampleNote:
      samples.length > 0 && total > samples.length
        ? `The first ${samples.length} of ${total.toLocaleString('en-GB')} lines, in log order. One noisy mod can fill them all.`
        : null,
  };
}
