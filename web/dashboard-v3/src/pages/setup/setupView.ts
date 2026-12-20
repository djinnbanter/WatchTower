/** Pure logic for the owner’s first-run setup (OnboardingRoutes.java:105-145). completedAt above zero is what starts scheduled rulebook checks (SetupWizardStore.finished()). */
import type { WireConfig, WireOnboardingDiscoveryStatus, WireOnboardingWizard, WireOutbound, WireSettings } from '../../api/wire.gen';
import { rulebookTurnOnPayload } from '../settings/rulebookView';
import { HOST_COPY, hostHow, hostLine, hostOf } from '../settings/hostChoice';
import { bindWarning, internetRows } from '../settings/settingsView';
import {
  ACCENT_NAMES, CHECK, CONNECT, GATES, HISTORY, NOTICES, PORT, REVIEW, THEME_NAMES, WELCOME,
} from './setupCopy';

type Rec = Record<string, unknown>;
const rec = (v: unknown): Rec => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : {});
const str = (v: unknown): string => (typeof v === 'string' ? v.trim() : '');

export type StepId = 'welcome' | 'look' | 'history' | 'connections' | 'first-check' | 'backups' | 'two-step' | 'review';
export const DONE = 'done';
export type ScreenId = StepId | typeof DONE;

/** Board order and minutes (setup.py STEPS). `title` is the rail label. */
export const STEPS: readonly { id: StepId; title: string; minutes: number; optional: boolean }[] = [
  { id: 'welcome', title: 'Welcome', minutes: 0.5, optional: false },
  { id: 'look', title: 'Look and time', minutes: 0.5, optional: false },
  { id: 'history', title: 'History and storage', minutes: 0.5, optional: false },
  { id: 'connections', title: 'Connections', minutes: 1, optional: false },
  { id: 'first-check', title: 'First check', minutes: 0.5, optional: false },
  { id: 'backups', title: 'Backups', minutes: 0.5, optional: true },
  { id: 'two-step', title: 'Two-step sign-in', minutes: 1, optional: true },
  { id: 'review', title: 'Review', minutes: 0.5, optional: false },
];

/** About N minutes left from this step on. A fixed estimate, not server data. */
export const minutesLeft = (stepIdx: number): number =>
  stepIdx >= STEPS.length ? 0 : Math.ceil(STEPS.slice(Math.max(stepIdx, 0)).reduce((m, s) => m + s.minutes, 0));

// ---------- the saved record ----------

/** The record v2 stores: free-form, unknown keys kept. Known keys: completed, completedAt, pausedAt, pauseReason, stepId, backupsDeferred, totpDeferred, discovery, baselineDays, internetUseStep, reminderDismissed. */
export type SetupRecord = Rec;

/** Owner only. Opens on an unsaved or unfinished record, setup=1, or a damaged file (with the server sentence). A failed read opens the desk. */
export function shouldOpenSetup(role: string | undefined, reply: WireOnboardingWizard | undefined, readFailed: boolean, params: { open: boolean }): { open: boolean; notice?: string } {
  if (role !== 'owner') return { open: false };
  const notice = reply?.damaged === true ? str(reply.message) || NOTICES.damaged : undefined;
  if (params.open) return notice ? { open: true, notice } : { open: true };
  if (readFailed || !reply) return { open: false };
  if (notice) return { open: true, notice };
  return { open: reply.saved !== true || rec(reply.state).completed !== true };
}

export function resumeStep(record: SetupRecord | undefined): StepId {
  const id = rec(record).stepId;
  return STEPS.find((s) => s.id === id)?.id ?? 'welcome';
}

/** Every step change saves this (v2 parity). It never sets completedAt, and keeps an old one on purpose: only Run setup again clears the record. */
export const pauseRecord = (prev: SetupRecord | undefined, stepId: StepId, now: number): SetupRecord => ({
  ...rec(prev), completed: false, pausedAt: now, pauseReason: 'step', stepId,
});

export const deferRecord = (prev: SetupRecord | undefined, which: 'backups' | 'totp'): SetupRecord => ({ ...rec(prev), [`${which}Deferred`]: true });

/** The one write that sets completedAt. Call it only from "Finish setup" on the review step. */
export function finishRecord(prev: SetupRecord | undefined, now: number): SetupRecord {
  if (!Number.isFinite(now) || now <= 0) throw new RangeError('finishRecord needs a time above zero');
  return { ...rec(prev), completed: true, completedAt: now, pauseReason: null };
}

export const relaunchBody = (): { state: null } => ({ state: null });
export const RELAUNCH_NOTE = NOTICES.relaunch;

// ---------- connections ----------

export type ConnectionRow = {
  /** The conf key for an internet row, else the settings body key. */
  key: string;
  kind: 'internet' | 'setting';
  group: 'server' | 'internet';
  name: string;
  hint: string;
  sends: string;
  /** Extra lines under the row (the rulebook row). */
  notes: string[];
  on: boolean;
  locked: boolean;
  lockedLine: string;
  /** The row that must be on first. */
  parent?: string;
};

const RULEBOOK_HOST = 'djinnbanter.github.io';
/** A bare host name: letters, digits, dashes and at least one dot. A scheme and path are cut off first. */
const realHost = (h: unknown): string | null => {
  const name = str(h).replace(/^[a-z]+:\/\//i, '').split(/[/?#:]/)[0] ?? '';
  return /^[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+$/.test(name) ? name : null;
};

export function connectionRows(outbound: Partial<WireOutbound> | undefined, settings: Partial<WireSettings> | undefined, role: string | undefined): ConnectionRow[] {
  const s = rec(settings);
  const locked = role !== 'owner';
  const mk = (r: Omit<ConnectionRow, 'locked' | 'lockedLine' | 'notes'> & { notes?: string[] }): ConnectionRow => ({
    notes: [], ...r, locked, lockedLine: locked ? CONNECT.ownerSets : '',
  });
  const rows: ConnectionRow[] = [];
  if (s.spark_mod_loaded === true) {
    rows.push(mk({ key: 'sparkEnabled', kind: 'setting', group: 'server', ...CONNECT.spark.sparkEnabled!, sends: '', on: s.spark_enabled === true }));
    rows.push(mk({ key: 'sparkAutoCaptureOnLag', kind: 'setting', group: 'server', ...CONNECT.spark.sparkAutoCaptureOnLag!, sends: '', on: s.spark_auto_capture_on_lag === true, parent: 'sparkEnabled' }));
  }
  const realHosts = new Map<string, string[]>();
  for (const c of Array.isArray(outbound?.calls) ? outbound.calls : []) {
    const found = (Array.isArray(c.hosts) ? c.hosts : []).map(realHost).filter((h): h is string => !!h);
    realHosts.set(c.conf_key, [...(realHosts.get(c.conf_key) ?? []), ...found]);
  }
  for (const r of internetRows(outbound)) {
    const hosts = [...new Set(realHosts.get(r.key) ?? [])];
    const goes = hosts.length ? ` Goes to ${hosts.join(', ')}.` : ` ${CONNECT.hostSet}`;
    if (r.key === 'RULEBOOK_UPDATES') {
      const host = hosts.find((h) => h === RULEBOOK_HOST) ?? hosts[0] ?? RULEBOOK_HOST;
      const c = CONNECT.rulebook;
      rows.push(mk({ key: r.key, kind: 'internet', group: 'internet', name: c.name, hint: c.hint(host), sends: c.sends(host), notes: [c.safety, c.stop], on: r.on }));
      continue;
    }
    const board = CONNECT.rows[r.key];
    rows.push(mk({ key: r.key, kind: 'internet', group: 'internet', name: board?.name ?? r.label, hint: board?.hint ?? '', sends: `${CONNECT.sendsPrefix}${r.sends}${goes}`, on: r.on }));
    if (r.key === 'MODRINTH_LOOKUP') {
      rows.push(mk({ key: 'modrinthAutoScanOnModChanges', kind: 'setting', group: 'internet', ...CONNECT.modrinthAuto, sends: '', on: s.modrinth_auto_scan_on_mod_changes === true, parent: r.key }));
    }
  }
  return rows;
}

/**
 * What the Connections step writes, or null when nothing changed. `picked` holds only the rows the owner touched; a missing key keeps the server value.
 * Turning a parent off turns its child off. Turning rulebook updates on adds rulebookSource through withRulebookSource.
 */
export function connectionChanges(rows: readonly ConnectionRow[], picked: Record<string, boolean>, form: Rec): Rec | null {
  if (rows.some((r) => r.locked)) return null;
  const eff = (r: ConnectionRow): boolean => {
    const up = r.parent ? rows.find((x) => x.key === r.parent) : undefined;
    return (picked[r.key] ?? r.on) && (!up || eff(up));
  };
  const internetUse: Record<string, boolean> = {};
  let body: Rec = {};
  for (const r of rows) {
    const now = eff(r);
    if (now === r.on) continue;
    if (r.kind === 'internet') internetUse[r.key] = now;
    else body[r.key] = now;
  }
  if (Object.keys(internetUse).length) body = { ...body, ...rulebookTurnOnPayload(internetUse, { ...form, rulebook_updates: false }) };
  return Object.keys(body).length ? body : null;
}

// ---------- history and storage ----------

/** The first check's look-back, 1 to 30 days, as the hours POST /api/settings reads. Nothing else is written. */
export const historyBody = (days: number): { lookbackHours: number } => ({
  lookbackHours: (Number.isFinite(days) ? Math.min(30, Math.max(1, Math.trunc(days))) : 1) * 24,
});

export function engineChoice(storage: { sqliteAvailable?: boolean; sqliteUnavailableReason?: string } | undefined, role: string | undefined): { canPickSqlite: boolean; why: string; detail: string } {
  if (role !== 'owner') return { canPickSqlite: false, why: HISTORY.ownerOnly, detail: '' };
  if (storage?.sqliteAvailable !== true) return { canPickSqlite: false, why: HISTORY.noSqlite, detail: str(storage?.sqliteUnavailableReason) };
  return { canPickSqlite: true, why: '', detail: '' };
}

// ---------- the first check ----------

/** Java stage ids (InitialDiscoveryRunner.java:35) with the board labels. */
export const DISCOVERY_STAGES: readonly { id: string; label: string }[] = [
  { id: 'window', label: 'Determine time window' },
  { id: 'collect', label: 'Collect logs, crashes, mods, server stats' },
  { id: 'analyze', label: 'Analyze server health' },
  { id: 'enrich', label: 'Link incidents' },
  { id: 'write', label: 'Write a quick report' },
  { id: 'finalize', label: 'Save your info' },
  { id: 'done', label: 'Finish setup' },
];
export const DISCOVERY_TIMEOUT_MS = 120_000;
export const DISCOVERY_POLL_MS = 400;
const MAX_POLL_FAILS = 3;

/** The server's modrinth_scan word. Missing, 'off' or anything else means no Modrinth line. */
export type ModrinthLine = 'running' | 'done';
export function modrinthLine(v: unknown): ModrinthLine | undefined {
  return v === 'running' || v === 'done' ? v : undefined;
}

export type DiscoveryCounts = { logs: number; crashes: number; jars: number; issues: number };
export type DiscoveryState =
  | { phase: 'idle' }
  | { phase: 'starting' }
  | { phase: 'running'; stageIndex: number; fails: number; startedAt: number; modrinth?: ModrinthLine }
  | { phase: 'done'; counts: DiscoveryCounts; modrinth?: ModrinthLine }
  | { phase: 'failed'; message: string; stageIndex?: number };
export type DiscoveryEvent =
  | { type: 'start' }
  | { type: 'start-reply'; status: number; now: number }
  | { type: 'poll'; reply: WireOnboardingDiscoveryStatus; now: number }
  | { type: 'poll-failed'; now: number }
  | { type: 'tick'; now: number }
  | { type: 'reset' };

type Running = Extract<DiscoveryState, { phase: 'running' }>;
const failedAt = (s: Running, message: string): DiscoveryState => ({ phase: 'failed', message, stageIndex: s.stageIndex });

export function discoveryReducer(state: DiscoveryState, ev: DiscoveryEvent): DiscoveryState {
  if (ev.type === 'reset') return { phase: 'idle' };
  if (ev.type === 'start') return state.phase === 'idle' || state.phase === 'failed' ? { phase: 'starting' } : state;
  if (ev.type === 'start-reply') {
    if (state.phase !== 'starting') return state;
    return ev.status === 202 || ev.status === 409 ? { phase: 'running', stageIndex: 0, fails: 0, startedAt: ev.now } : { phase: 'failed', message: CHECK.startFailed };
  }
  if (state.phase !== 'running') return state;
  const late = ev.now - state.startedAt >= DISCOVERY_TIMEOUT_MS;
  if (ev.type === 'tick') return late ? failedAt(state, CHECK.timedOut) : state;
  if (ev.type === 'poll-failed') {
    if (state.fails + 1 >= MAX_POLL_FAILS) return failedAt(state, CHECK.lostTouch);
    return late ? failedAt(state, CHECK.timedOut) : { ...state, fails: state.fails + 1 };
  }
  const r = ev.reply;
  if (r.running !== true) {
    if (r.success === true) {
      const c = rec(r.counts);
      const n = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v : 0);
      const mr = modrinthLine(r.modrinth_scan);
      return { phase: 'done', counts: { logs: n(c.logs), crashes: n(c.crashes), jars: n(c.jars), issues: n(c.active_issues) }, ...(mr ? { modrinth: mr } : {}) };
    }
    if (r.success === false) return failedAt(state, str(r.message) || CHECK.failBody);
  }
  if (late) return failedAt(state, CHECK.timedOut);
  const at = DISCOVERY_STAGES.findIndex((s) => s.id === r.stage);
  const mr = modrinthLine(r.modrinth_scan);
  return { ...state, fails: 0, stageIndex: at >= 0 ? at : state.stageIndex, ...(mr ? { modrinth: mr } : {}) };
}

// ---------- backups (1.0.0 has a folder, a script, S3-style storage, or none) ----------

export type BackupChoice = 'folder' | 's3' | 'other' | 'none' | 'later';

/** The v2 bodies. The S3-style form is the Settings one (PUT /api/backups/sources), reused by the screen. */
export const backupBodies = {
  folder: (path: string) => {
    const p = path.trim();
    return p ? { dirs: { dirs: [p] }, external: { trackingEnabled: true as const, trackingMode: 'off' as const } } : null;
  },
  none: () => ({ trackingEnabled: false as const, trackingMode: 'off' as const }),
  other: (hasToken: boolean, rotate: boolean, marker: string): Rec => {
    const m = marker.trim();
    return {
      trackingEnabled: true, ...(!hasToken || rotate ? { generateWebhookToken: true } : {}), backupSuppressLocalMissing: true,
      ...(m ? { backupExternalMarker: m, trackingMode: 'both' } : { trackingMode: 'webhook' }),
    };
  },
};

// ---------- the footer ----------

export type SetupGate = {
  discovery: DiscoveryState;
  /** Both /api/outbound and /api/settings answered, or /api/outbound failed. */
  connectionsReady: boolean;
  backup: { chosen: boolean; saved: boolean; busy: boolean };
  /** codesSaved is true when the owner was already enrolled. */
  tfa: { on: boolean; codesSaved: boolean };
};

/** Why Next is off, or an empty string when the step can go on. */
export function nextBlockedReason(step: StepId, g: SetupGate): string {
  if (step === 'connections') return g.connectionsReady ? '' : CONNECT.loading;
  if (step === 'first-check') return g.discovery.phase === 'done' ? '' : g.discovery.phase === 'running' || g.discovery.phase === 'starting' ? GATES.checkBusy : GATES.checkRun;
  if (step === 'backups') return g.backup.saved ? '' : g.backup.busy ? GATES.backupsBusy : g.backup.chosen ? GATES.backupsFinish : GATES.backupsPick;
  if (step === 'two-step') return g.tfa.on && g.tfa.codesSaved ? '' : g.tfa.on ? GATES.tfaTick : GATES.tfaSet;
  return '';
}

// ---------- welcome, port, review ----------

/** Server name, Minecraft, Loader, Mods, Java from three reads (P9). The server name is the live hostname; no Java route sends a server_name. */
export function welcomeFacts(meta: Partial<{ running_mod_count: number }> | undefined, facts: Rec | undefined, live: Rec | undefined): { k: string; v: string }[] {
  const f = rec(facts);
  const none = WELCOME.none;
  const n = rec(meta).running_mod_count;
  return [
    { k: 'Server', v: str(rec(live).hostname) || none },
    { k: 'Minecraft', v: str(f.minecraft) || none },
    { k: 'Loader', v: [str(f.loader), str(f.loader_version)].filter(Boolean).join(' ') || none },
    { k: 'Mods', v: typeof n === 'number' ? `${n} ${n === 1 ? 'mod' : 'mods'}` : none },
    { k: 'Java', v: str(f.java) || none },
  ];
}

/** The Welcome row: the setup's name and how WatchTower knows it, or Not found when the server sent none. */
export function hostRowView(raw: unknown): { k: string; v: string; how: string } {
  const h = hostOf(raw);
  return { k: HOST_COPY.label, v: h ? h.name : HOST_COPY.notFound, how: h ? hostHow(h) : '' };
}

export function portWarning(config: Partial<WireConfig> | null | undefined, settings: Partial<WireSettings> | null | undefined) {
  const port = settings?.dashboard_port;
  const bw = bindWarning(config, port);
  const lead = typeof port === 'number' && Number.isInteger(port) && port >= 1 && port <= 65535 ? `Port ${port}` : 'The dashboard port';
  return { show: bw.show, headline: PORT.head, detail: `${lead} shouldn’t be open to the internet. Reach it from this machine or through an SSH tunnel instead.`, linkLabel: PORT.link, wikiSlug: bw.wikiSlug };
}

export type SetupChoices = {
  theme: string; accent: string; timeLabel: string; days?: number; engine: 'json' | 'sqlite'; /** The engine the server runs now, when known. */ engineNow?: string; issues: number | null;
  sparkLoaded: boolean; sparkOn: boolean; sparkAuto: boolean; internet: string[];
  /** The saved backup choice in words (a folder, "Not tracked"), or empty when none was saved. */
  backup: string; tfa: boolean; codes: number;
  /** What the server resolved for where it runs (GET /api/settings host). Missing reads as Not found. */
  host?: unknown;
};
export type ReviewRow = { k: string; v: string; later: boolean; step: StepId };

export function reviewRows(record: SetupRecord | undefined, c: SetupChoices): ReviewRow[] {
  const baseline = rec(record).baselineDays;
  const days = c.days ?? (typeof baseline === 'number' && baseline >= 1 ? baseline : 1);
  const look = days === 1 ? 'the last day' : `the last ${days} days`;
  const net = c.internet.map((n, i) => (i ? n.charAt(0).toLowerCase() + n.slice(1) : n.charAt(0).toUpperCase() + n.slice(1))).join(', ');
  const spark = !c.sparkLoaded ? REVIEW.noSpark : c.sparkOn ? `Spark profiles on${c.sparkAuto ? ', taken when lag lasts' : ''}` : 'Spark profiles off';
  const rows: [string, StepId, boolean][] = [
    [hostLine(hostOf(c.host)), 'welcome', false],
    [`${THEME_NAMES[c.theme]?.[0] ?? c.theme} theme, ${(ACCENT_NAMES[c.accent] ?? c.accent).toLowerCase()} accent, times in ${c.timeLabel}`, 'look', false],
    [`Read ${look}${c.issues === null ? '' : `, and found ${c.issues} ${c.issues === 1 ? 'thing' : 'things'} worth a look`}`, 'history', false],
    [c.engine === 'sqlite' ? (c.engineNow === 'sqlite' ? 'SQLite database' : 'SQLite database, from the next restart') : 'Plain files', 'history', false],
    [spark, 'connections', false],
    [net || REVIEW.nothing, 'connections', false],
    [c.backup || REVIEW.notSetUp, 'backups', !c.backup],
    [c.tfa ? `On, with ${c.codes} recovery codes saved` : REVIEW.tfaOff, 'two-step', !c.tfa],
  ];
  return rows.map(([v, step, later], i) => ({ k: REVIEW.keys[i]!, v, later, step }));
}

