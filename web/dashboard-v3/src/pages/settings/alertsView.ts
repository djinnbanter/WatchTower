import type { WireRulebookRules } from '../../api/wire.gen';
import { checkRows, type CheckRow } from './engineView';

/** Settings > Alerts: the issue rules by area, in plain words. Titles come from the server (`title` on each rule row); the area is read off the rule id. */

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const str = (v: unknown): string => (typeof v === 'string' ? v.trim() : '');

export const ALERTS_INTRO = 'Turn off any alert you do not want raised as an issue. Turning one off only stops that alert. Nothing is edited or deleted.';
export const CHECKS_AREA = 'Checks';
export const NO_ALERT_MATCH = 'No alert matches that.';
export const NEEDS_NEWER_NOTE = 'Needs a newer WatchTower';

/** The word after `issue.` in a rule id, mapped to the area a person would look under. Areas show in this order. */
const AREA_OF_PREFIX: Readonly<Record<string, string>> = {
  backup: 'Backups',
  disk: 'Disk',
  memory: 'Memory',
  mod: 'Mods',
  join: 'Joining',
  world: 'World',
  pregen: 'World',
  lag: 'Performance',
  gc: 'Performance',
  crash: 'Crashes and stops',
  server: 'Crashes and stops',
  external: 'Crashes and stops',
  session: 'Crashes and stops',
  script: 'Scripts and datapacks',
  known: 'Known errors',
  config: 'Server setup',
  log: 'Server setup',
  panel: 'Server setup',
  host: 'Server setup',
  security: 'Server setup',
};

export const AREA_ORDER: readonly string[] = [
  'Backups', 'Disk', 'Memory', 'Mods', 'Joining', 'World', 'Performance', 'Crashes and stops', 'Scripts and datapacks', 'Known errors', 'Server setup', 'Other',
];

/** The area for a rule id. An id with no known prefix lands in Other. */
export function areaOf(id: string): string {
  const parts = id.split('.');
  return (parts[0] === 'issue' ? AREA_OF_PREFIX[parts[1] ?? ''] : undefined) ?? 'Other';
}

/** A title with the rulebook's placeholders worn smooth: "{n:plural:tag:tags} could not load" reads "Tags could not load". */
export function plainTitle(title: string, id: string): string {
  const t = title
    .replace(/\{[^{}:]*:plural:[^{}:]*:([^{}:]*)\}/g, '$1')
    .replace(/\{[^{}]*\}/g, '')
    .replace(/\s{2,}/g, ' ')
    .trim();
  return t ? t.charAt(0).toUpperCase() + t.slice(1) : id;
}

export type AlertRow = { id: string; title: string; on: boolean; locked: boolean; note: string };
export type AlertArea = { name: string; rows: AlertRow[]; total: number; onCount: number };

const hit = (q: string, ...parts: string[]) => !q || parts.some((p) => p.toLowerCase().includes(q));

/** The issue rules grouped by area. Search matches the title or the area name; `onlyOff` keeps the rules that are switched off. */
export function alertsView(doc: Partial<WireRulebookRules> | null | undefined, query = '', onlyOff = false) {
  const q = query.trim().toLowerCase();
  const issues = (Array.isArray(doc?.rules) ? doc.rules : []).map(rec).filter((r) => str(r.id) && (str(r.shows_on) === 'issues' || str(r.id).startsWith('issue.')));
  const all: Array<AlertRow & { area: string }> = issues.map((r) => {
    const id = str(r.id);
    const locked = r.needs_newer === true;
    return { id, area: areaOf(id), title: plainTitle(str(r.title), id), on: r.on === true && !locked, locked, note: locked ? NEEDS_NEWER_NOTE : '' };
  });
  const areas: AlertArea[] = [];
  for (const name of AREA_ORDER) {
    const inArea = all.filter((r) => r.area === name);
    if (!inArea.length) continue;
    const rows = inArea
      .filter((r) => (!onlyOff || !r.on) && hit(q, r.title, name))
      .map(({ area: _area, ...row }) => row)
      .sort((a, b) => a.title.localeCompare(b.title));
    areas.push({ name, rows, total: inArea.length, onCount: inArea.filter((r) => r.on).length });
  }
  const shown = areas.reduce((n, a) => n + a.rows.length, 0);
  return { areas: areas.filter((a) => a.rows.length), shown, total: all.length, off: all.filter((r) => !r.on).length };
}

/** The six checks, narrowed by the same search and filter. */
export function alertChecks(checks: unknown, query = '', onlyOff = false): { rows: CheckRow[]; total: number; onCount: number } {
  const q = query.trim().toLowerCase();
  const all = checkRows(checks);
  const rows = all.filter((c) => (!onlyOff || !c.on) && hit(q, c.name, c.help, CHECKS_AREA));
  return { rows, total: all.length, onCount: all.filter((c) => c.on).length };
}

export const alertsCount = (shown: number, total: number): string =>
  shown === total ? `Showing all ${total} ${total === 1 ? 'alert' : 'alerts'}` : `Showing ${shown} of ${total} ${total === 1 ? 'alert' : 'alerts'}`;

export const areaState = (onCount: number, total: number): string => (onCount === total ? `All ${total} on` : `${onCount} of ${total} on`);

export const alertToast = (title: string, on: boolean): string => (on ? `${title} is on again from the next scan.` : `${title} is off. It stops raising issues from the next scan.`);
