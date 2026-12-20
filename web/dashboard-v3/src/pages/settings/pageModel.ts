import type { WireConfig, WireSettings, WireUpdateCheck } from '../../api/wire.gen';
import { ACCENT_CHOICES, THEME_CHOICES, normalizeAccent, normalizeTheme } from '../../app/appearance';
import { hrefFor, settingsParams } from '../../app/pages';
import { isProblem, statusFor, type StorageDoc } from '../../storage/storage-view';
import { VIEW_ONLY_TITLE } from '../mods/view';
import { ROLE_LABEL, parseAccounts, type Role } from './accountsView';
import { describeAuditEvent, parseAuditRows } from './auditView';
import { UNDONE } from './engineView';
import { FIELDS, GROUP_NOTES, NEEDS_HELP } from './fields';
import { hostLine, hostOf } from './hostChoice';
import {
  BIND_WIKI_SLUG, ONLY_OWNER_CHANGE, SETTINGS_TILES, bindWarning, fieldDisabled, tileSummary, updateSentence, validateField,
} from './settingsView';
import type { FieldSpec, FormPanel, SectionId, SettingsForm } from './types';
import { stampLabel } from './whenLabels';

/** What the person typed, by key: the text of a number box, a switch value, or a picked option. Only changed keys are here. */
export type Edits = Record<string, string | boolean>;

export const HOME_NOTE = 'Pick a section to change its settings.';
export const SAVE_FAILED_BAR = 'Fix the one in red first.';
export const UNDO_DONE = UNDONE;

const fieldOf = (key: string): FieldSpec | undefined => FIELDS.find((f) => f.key === key);

/** The section named by `panel=` (or `section=`). `account` is the board's Your account section. Old rulebook links already resolve to About in settingsParams. */
export function sectionFromSearch(search: string): { section?: SectionId } {
  const params = new URLSearchParams(search);
  const raw = (params.get('panel') || params.get('section') || '').trim().toLowerCase();
  if (raw === 'account') return { section: 'account' };
  const { panel } = settingsParams(search);
  return panel ? { section: panel } : {};
}

// ---------- edits, errors and the save bar ----------

const sameValue = (f: FieldSpec | undefined, base: unknown, edit: string | boolean): boolean => {
  if (f?.kind === 'number') return typeof edit === 'string' && edit.trim() !== '' && Number(edit) === Number(base);
  return String(base) === String(edit);
};

/** The keys whose edit differs from what the server has, in page order. */
export function editedKeys(base: SettingsForm, edits: Edits): string[] {
  return FIELDS.map((f) => f.key).filter((k) => k in edits && !sameValue(fieldOf(k), base[k], edits[k]!));
}

/** The base form with the edits laid over it. A number box that does not hold a number keeps its text, so the error can name it. */
export function formWith(base: SettingsForm, edits: Edits): SettingsForm {
  const out: SettingsForm = { ...base };
  for (const [k, v] of Object.entries(edits)) {
    const f = fieldOf(k);
    if (f?.kind === 'number' && typeof v === 'string') {
      const r = validateField(f, v);
      out[k] = r.ok ? r.value : v;
    } else out[k] = v;
  }
  return out;
}

/** An error for each edited number box that is not in range. A box that is switched off is never an error (board `dis`). */
export function fieldErrors(base: SettingsForm, edits: Edits): Record<string, string> {
  const form = formWith(base, edits);
  const out: Record<string, string> = {};
  for (const k of editedKeys(base, edits)) {
    const f = fieldOf(k);
    const v = edits[k];
    if (f?.kind !== 'number' || typeof v !== 'string' || fieldDisabled(f, form)) continue;
    const r = validateField(f, v);
    if (!r.ok) out[k] = r.error;
  }
  return out;
}

const TITLE: Record<string, string> = Object.fromEntries(SETTINGS_TILES.flatMap((g) => g.tiles).map((t) => [t.id, t.title]));
const joinAnd = (xs: string[]): string => (xs.length <= 2 ? xs.join(' and ') : `${xs.slice(0, -1).join(', ')} and ${xs[xs.length - 1]}`);

/** The names of the sections the changed keys live in. */
export function changedIn(keys: string[]): string[] {
  const names: string[] = [];
  for (const k of keys) {
    const n = TITLE[fieldOf(k)?.panel ?? ''];
    if (n && !names.includes(n)) names.push(n);
  }
  return names;
}

/** Board `dirtyText`: "2 unsaved changes in General and Monitoring." with " Fix the one in red first." when a box is wrong. */
export function unsavedLine(keys: string[], hasError: boolean): string {
  const where = changedIn(keys);
  return `${keys.length} unsaved ${keys.length === 1 ? 'change' : 'changes'}${where.length ? ` in ${joinAnd(where)}` : ''}.${hasError ? ` ${SAVE_FAILED_BAR}` : ''}`;
}

export const savedToast = (secs: unknown): string =>
  `Saved. The new settings apply from the next check, within ${typeof secs === 'number' && secs > 0 ? secs : 60} seconds.`;

/** Whether a field can be changed by this person, and the tooltip when it cannot. */
export function fieldAccess(spec: FieldSpec, role: string | undefined, canWrite: boolean): { disabled: boolean; title: string } {
  if (!canWrite) return { disabled: true, title: VIEW_ONLY_TITLE };
  if (spec.ownerOnly && role !== 'owner') return { disabled: true, title: ONLY_OWNER_CHANGE };
  return { disabled: false, title: '' };
}

/** A switched-off field says what to turn on instead of its own help. */
export const fieldHelp = (spec: FieldSpec, form: SettingsForm): string =>
  spec.needs && fieldDisabled(spec, form) ? NEEDS_HELP[spec.needs] ?? spec.help ?? '' : spec.help ?? '';

// ---------- panels ----------

export type PanelModel = { title: string; fields: FieldSpec[] };

/** The panels of a form section, in board order. */
export function panelsFor(panel: FormPanel): PanelModel[] {
  const out: PanelModel[] = [];
  for (const f of FIELDS.filter((x) => x.panel === panel)) {
    const p = out.find((x) => x.title === f.group);
    if (p) p.fields.push(f);
    else out.push({ title: f.group, fields: [f] });
  }
  return out;
}

/** "today at 03:12" or "on Thu 29 at 03:12". Empty when the time cannot be read. */
export function whenSentence(iso: string, now: Date, zone: string | undefined): string {
  const label = stampLabel(iso, now, zone, false);
  if (label.startsWith('Today ')) return `today at ${label.slice(6)}`;
  const m = /^(.+) (\d\d:\d\d)$/.exec(label);
  return m ? `on ${m[1]} at ${m[2]}` : '';
}

export type NoteCtx = { daysUntilFull?: number; lastBackupAt?: string; sparkLoaded?: boolean; modrinthOn?: boolean; now: Date; zone?: string };

/** A panel's note. Disk, Spark and "When a backup is late" read live data; the rest are fixed. */
export function groupNote(group: string, ctx: NoteCtx): string {
  if (group === 'Disk') {
    const d = ctx.daysUntilFull;
    if (typeof d !== 'number' || !Number.isFinite(d) || d < 0) return '';
    const n = Math.max(1, Math.round(d));
    return `Today about ${n} ${n === 1 ? 'day' : 'days'} of space are left at the current rate.`;
  }
  if (group === 'When a backup is late') {
    const when = ctx.lastBackupAt ? whenSentence(ctx.lastBackupAt, ctx.now, ctx.zone) : '';
    return when ? `The last one finished ${when}.` : '';
  }
  if (group === 'Spark') {
    if (ctx.sparkLoaded === undefined) return '';
    return ctx.sparkLoaded ? 'Spark is installed. Profiles open on the Spark page.' : 'Spark is not loaded on this server. Profiles open on the Spark page.';
  }
  return GROUP_NOTES[group] ?? '';
}

/** The Backups section's last panel. No panel found is the board's sentence; a found one is named. */
export function hostPanelLine(panel: unknown, displayName: unknown): string {
  const lead = 'Running under Crafty, Pterodactyl or another panel? WatchTower can track the panel’s zip backups without taking over its schedule.';
  const name = typeof displayName === 'string' && displayName.trim() ? displayName.trim() : typeof panel === 'string' ? panel.trim() : '';
  const none = !name || name.toLowerCase() === 'none';
  return `${lead} ${none ? 'No panel was found on this server.' : `WatchTower found ${name}.`}`;
}

// ---------- the tile grid ----------

export type TileCtx = {
  role?: string;
  username?: string;
  twoStep?: boolean;
  theme?: unknown;
  accent?: unknown;
  zone?: string;
  hostname?: string;
  port?: unknown;
  backupDir?: string;
  storage?: StorageDoc | null;
  dataKeptBytes?: number;
  accounts?: unknown;
  audit?: unknown;
  canRead?: boolean;
  version?: string;
  update?: Partial<WireUpdateCheck> | null;
  /** Owner only: the Internet use state line, built from the calls list. */
  internetLine?: string;
  now: Date;
};

/** A home tile is a summary only: the title, one line saying how things stand, and a link into the panel where it is edited. */
export type TileView = {
  id: string;
  title: string;
  line: string;
  openLabel: string;
  href: string;
};

const lower = (s: string): string => (s ? s.charAt(0).toLowerCase() + s.slice(1) : s);

export function storageSummary(doc: StorageDoc | null | undefined): string {
  if (!doc) return '';
  if (doc.pending === 'export') return 'Switching back to JSON files at the next restart.';
  if (doc.pending === 'import') return 'Switching to the database at the next restart.';
  const where = doc.engine === 'sqlite' ? 'the database (SQLite)' : 'JSON files';
  if (isProblem(doc)) return `Records are in ${where}, but it has a problem. Open Storage to see what to do.`;
  return statusFor(doc).word === 'Working' ? `Records are in ${where}, working normally.` : `Records are in ${where}.`;
}

export function auditSummary(doc: unknown, now: Date, zone: string | undefined): string {
  const rows = parseAuditRows(doc).rows;
  if (!rows.length) return '';
  const r = rows.reduce((a, b) => (Date.parse(b.at) > Date.parse(a.at) ? b : a));
  const when = whenSentence(r.at, now, zone);
  return `The newest entry: ${r.actor} ${lower(describeAuditEvent(r))}${when ? ` ${when}` : ''}.`;
}

export function appearanceSummary(theme: unknown, accent: unknown): string {
  const t = THEME_CHOICES.find((x) => x.id === (normalizeTheme(theme) ?? 'dark'))?.label ?? 'Dark';
  const a = ACCENT_CHOICES.find((x) => x.id === (normalizeAccent(accent) ?? 'amber'))?.label ?? 'Amber';
  return `${t} theme, ${a} accent.`;
}

export function aboutSummary(version: string | undefined, update: Partial<WireUpdateCheck> | null | undefined): string {
  const v = `WatchTower ${version || 'unknown'}.`;
  if (update?.enabled !== true || update.error) return v;
  return update.update_available === true ? `${v} A newer build is on Modrinth.` : `${v} You have the newest release.`;
}

const word = (b: unknown) => (b === true ? 'on' : 'off');
const num = (v: unknown) => String(v);

/** The one line a tile shows. A tile whose live data has not arrived says what the section is for instead of going blank. */
function lineFor(id: string, form: SettingsForm, c: TileCtx): string {
  const on = (b: boolean | undefined) => (b ? 'on' : 'off');
  switch (id) {
    case 'general':
      return (c.hostname ? tileSummary('general', { ...form, hostname: c.hostname, dashboard_port: c.port ?? form.dashboard_port }) : '') || `Update check is ${word(form.update_check)}.`;
    case 'monitoring':
      return `Lag is flagged below ${num(form.tps_warn)} TPS or above ${num(form.mspt_warn)} ms a tick. Checked every ${num(form.ops_log_scan_sec)} seconds.`;
    case 'alerts':
      return `Disk warning at ${num(form.disk_warn_pct)}% full, or ${num(form.disk_fill_warn_days)} days from full. Switch single alerts on or off.`;
    case 'integrations':
      return `Modrinth lookup is ${word(form.modrinth_lookup)}. Spark is ${word(form.spark_enabled)}.`;
    case 'backups':
      return c.backupDir ? `Backups are read from ${c.backupDir}.` : `A backup counts as late after ${num(form.backup_stale_hours)} hours.`;
    case 'storage':
      return storageSummary(c.storage) || 'Where WatchTower keeps its own records.';
    case 'data_kept':
      return typeof c.dataKeptBytes === 'number' && Number.isFinite(c.dataKeptBytes)
        ? `Using ${c.dataKeptBytes < 1024 ? `${c.dataKeptBytes} B` : c.dataKeptBytes < 1024 * 1024 ? `${Math.round(c.dataKeptBytes / 1024)} KB` : `${(c.dataKeptBytes / (1024 * 1024)).toFixed(1)} MB`} across saved history and charts.`
        : 'How long WatchTower keeps history, saved reports, issues and charts.';
    case 'internet':
      return c.internetLine || 'Which calls to the internet are allowed. Each one is listed.';
    case 'account':
      return c.username ? `Signed in as ${c.username}, ${ROLE_LABEL[c.role as Role] ?? c.role ?? 'Viewer'}. Two-step sign-in is ${on(c.twoStep)}.` : 'Your name, role and sign-in.';
    case 'accounts': {
      if (c.role !== 'owner') return 'Only the owner can manage accounts.';
      const names = parseAccounts(c.accounts).filter((a) => !a.disabled).map((a) => a.name);
      return names.length ? `${names.join(', ')} can sign in.` : 'Who can sign in, and what each person can do.';
    }
    case 'security':
      return c.username ? `Two-step sign-in is ${on(c.twoStep)} for your account.` : 'Your password and two-step sign-in.';
    case 'audit':
      return c.canRead === false ? 'Only admins and the owner can read the audit log.' : auditSummary(c.audit, c.now, c.zone) || 'Every sign-in and every change, newest first.';
    case 'appearance':
      return appearanceSummary(c.theme, c.accent);
    case 'about':
      return aboutSummary(c.version, c.update);
    default:
      return '';
  }
}

/** The home grid: three groups, board order. Internet use is the one tile the board lacks, and only the owner sees it. */
export function tileGroups(form: SettingsForm, c: TileCtx): Array<{ name: string; tiles: TileView[] }> {
  return SETTINGS_TILES.map((g) => ({
    name: g.name,
    tiles: g.tiles
      .filter((t) => t.id !== 'internet' || c.role === 'owner')
      .map((t) => {
        return {
          id: t.id,
          title: t.title,
          line: lineFor(t.id, form, c) || t.lead,
          openLabel: t.id === 'account' ? 'Open your account' : `Open ${t.title}`,
          href: hrefFor('settings', { panel: t.id }),
        };
      }),
  }));
}

// ---------- About ----------

export const ABOUT_PARAGRAPH =
  'WatchTower runs on this Minecraft server. Files it writes stay in the server’s watchtower folder. Nothing is sent to us. Modrinth lookup is optional in Settings. WatchTower only downloads a jar when you turn on mod updates and ask it to.';
export const ABOUT_SOURCE = 'Source code and releases: github.com/djinnbanter/WatchTower and Modrinth.';

/** The About update line. A clean check reads as the board does; every other case is the shared sentence. */
export function updateLine(update: Partial<WireUpdateCheck> | null | undefined, failed: boolean): string {
  if (!failed && update?.enabled === true && !update.error && update.update_available !== true) return 'You have the newest version.';
  return updateSentence(update, failed);
}

type Facts = { config?: Partial<WireConfig> | null; settings?: Partial<WireSettings> | null; storage?: StorageDoc | null };

/** The facts list. Minecraft and loader and the Spark and host panel versions have no server field (NEEDS DATA D6), so they are not drawn. */
export function aboutFacts({ config, settings, storage }: Facts): Array<{ k: string; v: string }> {
  const host = hostOf(settings?.host);
  const panel = (settings?.panel_display_name || settings?.panel || '').trim();
  const out: Array<{ k: string; v: string }> = [
    { k: 'Server', v: config?.hostname || settings?.hostname || 'Unknown' },
    { k: 'Dashboard port', v: typeof settings?.dashboard_port === 'number' ? String(settings.dashboard_port) : 'Unknown' },
    { k: 'Host panel', v: host ? hostLine(host) : !panel || panel.toLowerCase() === 'none' ? 'None found' : panel },
  ];
  if (typeof settings?.spark_mod_loaded === 'boolean') out.push({ k: 'Spark', v: settings.spark_mod_loaded ? 'Installed' : 'Not loaded' });
  if (storage) out.push({ k: 'Records kept in', v: storage.engine === 'sqlite' ? 'Database (SQLite)' : 'JSON files' });
  out.push({ k: 'Licence', v: 'GPL-3.0-or-later' });
  return out;
}

export const bindNote = (config: Partial<WireConfig> | null | undefined, port: unknown) => ({ ...bindWarning(config, port), href: hrefFor('docs', { wiki: BIND_WIKI_SLUG }) });
