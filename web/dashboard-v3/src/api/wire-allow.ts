/**
 * The shared allow-list reader: `contracts/wire/preview-allow.json`, the named exceptions a preview fixture may carry.
 * Moved out of `contract.test.ts` (R65 T13) so the v3 contract test reads the same list through the same code.
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

export type AllowEntry = { route?: string; field?: string; reason?: string; until?: string; permanent?: string };

const WIRE = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..', '..', 'contracts', 'wire');

export function loadAllow(): AllowEntry[] {
  const doc = JSON.parse(readFileSync(join(WIRE, 'preview-allow.json'), 'utf8')) as { entries: AllowEntry[] };
  return doc.entries;
}

/** An entry covers its route and field, and everything under the field (`*` is the whole route). */
export function allowCovers(e: AllowEntry, route: string, field: string): boolean {
  if (e.route !== route) return false;
  if (e.field === '*') return true;
  return field === e.field || field.startsWith(`${e.field}.`) || field.startsWith(`${e.field}[]`);
}

export type SprintStatus = Map<string, string>;

/** Sprint ids and their status, read from the tracker's `id: "R1", ..., status: "done"` rows. */
export function sprintStatusFromTracker(html: string): SprintStatus {
  const out: SprintStatus = new Map();
  for (const m of html.matchAll(/id:\s*"([A-Z]+\d*[a-z]?)"[^}]*?status:\s*"([a-z ]+)"/g)) {
    out.set(m[1]!, m[2]!);
  }
  return out;
}

const PAST = new Set(['done', 'dropped', 'replaced']);

/** An entry is past its sprint once that sprint is closed (or dropped). An unknown sprint id also fails. */
export function expiryProblem(e: AllowEntry, sprints: SprintStatus): string | null {
  if (e.until === undefined) return null;
  const status = sprints.get(e.until);
  const name = `${e.route} ${e.field}`;
  if (status === undefined) return `${name}: until ${e.until} is not a sprint on the tracker`;
  if (PAST.has(status)) return `${name}: until ${e.until}, which is ${status}; remove the field or the entry`;
  return null;
}
