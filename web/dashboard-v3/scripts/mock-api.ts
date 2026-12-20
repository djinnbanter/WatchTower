import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import type { IncomingMessage, ServerResponse } from 'node:http';
import type { Plugin } from 'vite';
import type { RoutePath } from '../src/api/routes.gen';
import {
  MOCK_FORENSICS_CLASS_CATALOG,
  MOCK_FORENSICS_CONFIG_HEALTH,
  MOCK_FORENSICS_STATUS,
  MOCK_CONFIG_OWNERS,
  MOCK_CREATE_DEPENDENTS,
  MOCK_MOD_VERSIONS,
  MOCK_MODRINTH_BODIES,
  applyMockTomlFields,
  createInitialConfigFiles,
  parseSimpleTomlForm,
  type MockConfigEntry,
  type MockConfigField,
} from './mock-mods-data';
import { MOCK_ALL_VERSIONS, thisGameVersionOnly } from './mock-versions-data';
import { applySparkVariant } from './mock-spark';
import { FIXTURE_NOW, shiftDoc, shiftsPath } from './mock-now';
import { applyCloudScenario, applyRulebookScenario, createStage7State, handleStage7, sessionExtras, stage7Handles } from './mock-stage7';
import { createStage8State, handleStage8, stage8Handles } from './mock-stage8';
import { BOARD_HOURLY } from './mock-stage8-data';
import { withExtraUpdates } from './mock-updates-data';

const here = path.dirname(fileURLToPath(import.meta.url));
const defaultDir = path.join(here, '..', 'mock', 'routes');

/** `/api/overview/meta` becomes `overview-meta.json`, the same name contracts/wire uses. */
/** Same order as RequestPolicy.java: a read-only account is refused first, then a writer without the capability. */
export function issueWriteDenial(a: { role: string; capabilities: string[] }, cap: string | null): 'read_only_account' | 'capability_required' | null {
  if (a.role === 'viewer') return 'read_only_account';
  if (cap && a.role !== 'owner' && !a.capabilities.includes(cap)) return 'capability_required';
  return null;
}

export function mockFileFor(route: RoutePath): string {
  return route.replace(/^\/api\//, '').replace(/\//g, '-') + '.json';
}

type Next = () => void;
type Body = Record<string, unknown>;
type Reply = { status: number; body: unknown; contentType?: string; headers?: Record<string, string> };
type Role = 'owner' | 'admin' | 'viewer';
type Account = { name: string; role: Role; twoStep: boolean; mustChange: boolean; capabilities: string[]; password: string };
type Params = {
  as: string | null;
  storage: string | null;
  story: string | null;
  crashes: string | null;
  cloud: string | null;
  /** Live: `space` is the AMP host (no disk activity, 12% of 176.6 GB used, write latency only). */
  disk: string | null;
  /** Live: `amp` serves the AMP pack's 10 s and 30 s buckets (avg and max), shifted to end now. */
  history: string | null;
  /** Overview Backups card and Backups page: amp, none, off, broken, failed or checking. Unset keeps the Ironvale files. */
  backups: string | null;
  modrinthOff: boolean;
  configsOff: boolean;
  mutateOff: boolean;
  /** Settings > About: downloaded (default), not-published or pinned. */
  rulebook?: string | null;
  /** Settings > About: `open` shows the port warning (the dashboard listens on every interface). */
  bind?: string | null;
};

const PASSWORD = 'lantern-2026';
const TWO_STEP_CODE = '246810';
const RECOVERY_CODE = 'ABCD-EFGH-IJKL';
const MAX_FAILURES = 5;
const CAPABILITIES = ['mods.mutate', 'mods.disable', 'mods.config', 'crashes.review', 'support.compose'];

function seedAccounts(): Map<string, Account> {
  const rows: Omit<Account, 'password'>[] = [
    { name: 'ella', role: 'owner', twoStep: true, mustChange: false, capabilities: [] },
    { name: 'sam_ops', role: 'admin', twoStep: true, mustChange: false, capabilities: ['crashes.review', 'support.compose'] },
    { name: 'marlowe', role: 'viewer', twoStep: false, mustChange: false, capabilities: [] },
    { name: 'watchtower', role: 'owner', twoStep: false, mustChange: true, capabilities: [] },
  ];
  return new Map(rows.map((r) => [r.name.toLowerCase(), { ...r, password: PASSWORD }]));
}

function fail(status: number, error: string, message?: string): Reply {
  return { status, body: message ? { error, message } : { error } };
}

function readJson(file: string): Body {
  return JSON.parse(fs.readFileSync(file, 'utf8')) as Body;
}

async function readRawBody(req: IncomingMessage): Promise<Buffer> {
  const chunks: Buffer[] = [];
  for await (const c of req) chunks.push(Buffer.from(c));
  return Buffer.concat(chunks);
}

async function readBody(req: IncomingMessage): Promise<Body> {
  const raw = await readRawBody(req);
  try {
    const v = JSON.parse(raw.toString('utf8')) as unknown;
    return v && typeof v === 'object' ? (v as Body) : {};
  } catch {
    return {};
  }
}

/** The page URL carries the preview switches (?as=, ?storage=, ?story=), and the browser sends it as Referer. */
function pageParams(req: IncomingMessage): Params {
  const ref = req.headers?.referer;
  try {
    const q = new URL(Array.isArray(ref) ? ref[0] : (ref ?? '')).searchParams;
    return {
      as: q.get('as'),
      storage: q.get('storage'),
      story: q.get('story'),
      crashes: q.get('crashes'),
      cloud: q.get('cloud'),
      disk: q.get('disk'),
      history: q.get('history'),
      backups: q.get('backups'),
      modrinthOff: q.get('modrinthOff') === '1',
      configsOff: q.get('configsOff') === '1',
      mutateOff: q.get('mutateOff') === '1',
      rulebook: q.get('rulebook'),
      bind: q.get('bind'),
    };
  } catch {
    return { as: null, storage: null, story: null, crashes: null, cloud: null, disk: null, history: null, backups: null, modrinthOff: false, configsOff: false, mutateOff: false };
  }
}

/** The server's own username rule (DashboardAuthStore.validateUsername). */
function usernameProblem(name: string): string | null {
  if (name.length < 3 || name.length > 32) return 'Username must be 3-32 characters';
  if (!/^[a-zA-Z0-9_-]+$/.test(name)) return 'Username may only contain letters, numbers, _ and -';
  return null;
}

/**
 * ?backups= scenarios, built from mock/backups/amp.json (the AMP pack, one 0.6 GB backup 18 days old, test restore passed).
 * Only /api/ops-cache, /api/overview/meta and the test restore status change; the Check and Test restore buttons still act on the Ironvale files.
 */
function backupsScenarioState(name: string): { backups_live: Body; meta: Body; job: Body } {
  const amp = JSON.parse(fs.readFileSync(path.join(defaultDir, '..', 'backups', 'amp.json'), 'utf8')) as { backups_live: Body & { inventory: Body[] }; test_restore_job: Body; meta: Body };
  const live = JSON.parse(JSON.stringify(amp.backups_live)) as Body & { inventory: Body[]; last_backup: Body };
  let meta: Body = { ...amp.meta };
  let job: Body = { ...amp.test_restore_job };
  const row = live.inventory[0]!;
  const verify = (row.verify ?? {}) as Body;
  if (name === 'none') {
    live.inventory = [];
    live.last_backup = {};
    live.inventory_summary = { file_count: 0, total_gb: 0 };
    meta = { backup_mode: 'local_only', backup_nudge: { active: false, domain: 'backups' } };
    job = {};
  } else if (name === 'off') {
    return { backups_live: {}, meta: { backup_mode: 'none', backup_nudge: { active: false, domain: 'backups' }, backups_scanned_at: undefined, age_hours: undefined }, job: {} };
  } else if (name === 'broken') {
    row.verify = { ...verify, status: 'broken', findings: ['truncated_or_unreadable'] };
    job = {};
  } else if (name === 'failed') {
    job = { ...job, status: 'error', error: 'insufficient_disk' };
  } else if (name === 'checking') {
    row.verify = { status: 'pending', mode: 'light', findings: [] };
    job = {};
  }
  return { backups_live: live, meta, job };
}

/** All state lives in this closure, so each handler starts signed out from the seed accounts. */
export function createMockHandler(dir: string = defaultDir, opts?: { serveLegacyReport?: boolean }) {
  const accounts = seedAccounts();
  const s7 = createStage7State();
  const s8 = createStage8State();
  let user: Account | null = null;
  let twoStepDone = false;
  let seenAs: string | null = null;
  let seenStorage: string | null = null;
  let seenStory: string | null = null;
  let seenCrashes: string | null = null;
  let seenCloud: string | null = null;
  let seenRulebook: string | null = null;
  let storageMode: 'damaged' | 'stopped' | 'unknown' | null = null;
  let storyMode: 'calm' | 'degraded' = 'degraded';
  let crashesMode: 'one' | 'many' = 'one';
  let diskMode: 'activity' | 'space' = 'activity';
  let historyMode: 'sample' | 'amp' = 'sample';
  let seenDisk: string | null = null;
  let seenHistory: string | null = null;
  let seenBackups: string | null = null;
  let backupsScenario: string | null = null;
  let recovery: string | null = null;
  const failures = new Map<string, number>();
  const codeFailures = { n: 0 };

  const load = (name: string) => withExtraUpdates(name, readJson(path.join(dir, name)));
  const blocked = (key: string) => (failures.get(key) ?? 0) >= MAX_FAILURES;
  const miss = (key: string) => failures.set(key, (failures.get(key) ?? 0) + 1);
  const expired = () => fail(401, 'session_expired', 'Session expired, sign in again');
  const isOwner = () => user?.role === 'owner';

  /** A new ?as= or ?storage= value seeds the scenario once; later pages without it keep it. */
  function seed(p: Params): void {
    if (p.as && p.as !== seenAs) {
      seenAs = p.as;
      const a = accounts.get(p.as.toLowerCase());
      if (a) {
        user = a;
        twoStepDone = true;
      }
    }
    if (p.storage && p.storage !== seenStorage) {
      seenStorage = p.storage;
      storageMode = p.storage === 'damaged' || p.storage === 'stopped' || p.storage === 'unknown' ? p.storage : null;
    }
    if (p.story && p.story !== seenStory) {
      seenStory = p.story;
      storyMode = p.story === 'calm' ? 'calm' : 'degraded';
    }
    if (p.disk && p.disk !== seenDisk) {
      seenDisk = p.disk;
      diskMode = p.disk === 'space' ? 'space' : 'activity';
    }
    if (p.backups && p.backups !== seenBackups) {
      seenBackups = p.backups;
      backupsScenario = p.backups;
      // Ironvale's cloud bucket does not belong to these scenarios: show the block as not set up unless ?cloud= says otherwise.
      if (!p.cloud) applyCloudScenario(s7, 'off');
    } else if (!p.backups && p.as && backupsScenario) {
      // A fresh landing (it carries ?as=) without ?backups= goes back to the default; in-app links drop the params and keep the scenario.
      seenBackups = null;
      backupsScenario = null;
      applyCloudScenario(s7, seenCloud ?? 'ok');
    }
    if (p.history && p.history !== seenHistory) {
      seenHistory = p.history;
      historyMode = p.history === 'amp' ? 'amp' : 'sample';
    }
    if (p.cloud && p.cloud !== seenCloud) {
      seenCloud = p.cloud;
      applyCloudScenario(s7, p.cloud);
    }
    if (p.rulebook && p.rulebook !== seenRulebook) {
      seenRulebook = p.rulebook;
      applyRulebookScenario(s7, p.rulebook);
    }
    if (p.bind) s7.bindOpen = p.bind === 'open';
    if (p.crashes && p.crashes !== seenCrashes) {
      seenCrashes = p.crashes;
      crashesMode = p.crashes === 'many' ? 'many' : 'one';
    }
  }

  function has(a: Account, cap: string): boolean {
    return a.role === 'owner' ? CAPABILITIES.includes(cap) : a.capabilities.includes(cap);
  }

  function session(): Reply {
    if (!user) return { status: 200, body: load('auth-session.signed-out.json') };
    const a = user;
    const pending = a.twoStep && !twoStepDone;
    return {
      status: 200,
      body: {
        ...load('auth-session.json'),
        ...sessionExtras(s7, a),
        username: a.name,
        role: a.role,
        can_write: a.role !== 'viewer',
        can_manage_accounts: a.role === 'owner',
        can_mutate_mods: has(a, 'mods.mutate'),
        can_disable_mods: has(a, 'mods.disable'),
        can_edit_configs: has(a, 'mods.config'),
        can_review_crashes: has(a, 'crashes.review'),
        can_compose_support: has(a, 'support.compose'),
        capabilities: [...a.capabilities],
        must_change_password: a.mustChange,
        totp_enabled: a.twoStep,
        totp_required: pending,
        fully_authenticated: !pending,
      },
    };
  }

  function login(body: Body): Reply {
    const key = String(body.username ?? '').trim().toLowerCase();
    if (blocked(key)) return fail(429, 'too_many_attempts', 'Too many login attempts. Try again later.');
    const a = accounts.get(key);
    if (!a || body.password !== a.password) {
      miss(key);
      return fail(401, 'invalid_credentials', 'Invalid username or password');
    }
    failures.delete(key);
    user = a;
    twoStepDone = !a.twoStep;
    return {
      status: 200,
      body: { ok: true, username: a.name, role: a.role, must_change_password: a.mustChange, totp_required: a.twoStep },
    };
  }

  function totp(body: Body): Reply {
    if (!user) return expired();
    if (!user.twoStep) return fail(400, 'totp_not_enabled', '2FA is not enabled');
    if (codeFailures.n >= MAX_FAILURES) {
      return fail(429, 'too_many_codes', 'Too many codes tried. Wait 15 minutes, then sign in again.');
    }
    const expected = body.recovery === true ? RECOVERY_CODE : TWO_STEP_CODE;
    if (String(body.code ?? '').trim().toUpperCase() !== expected) {
      codeFailures.n += 1;
      return fail(401, 'invalid_code', 'Invalid authenticator or recovery code');
    }
    codeFailures.n = 0;
    twoStepDone = true;
    return { status: 200, body: { ok: true, username: user.name, must_change_password: user.mustChange } };
  }

  /** Takes the new name when it is valid and free; returns the server's message when it is not. */
  function rename(a: Account, wanted: string): string | null {
    const problem = usernameProblem(wanted);
    if (problem) return problem;
    const owner = accounts.get(wanted.toLowerCase());
    if (owner && owner !== a) return 'Username already in use';
    accounts.delete(a.name.toLowerCase());
    a.name = wanted;
    accounts.set(wanted.toLowerCase(), a);
    return null;
  }

  function changePassword(body: Body): Reply {
    const a = user;
    if (!a) return expired();
    const next = String(body.new_password ?? '');
    if (next.length < 8) return fail(400, 'weak_password', 'Password must be at least 8 characters');
    const key = a.name.toLowerCase();
    if (blocked(key)) return fail(429, 'too_many_attempts', 'Too many login attempts. Try again later.');
    if (body.current_password !== a.password) {
      miss(key);
      return fail(401, 'invalid_password', 'Current password is incorrect');
    }
    failures.delete(key);
    const wanted = String(body.username ?? '').trim();
    if (a.mustChange) {
      if (!wanted) return fail(400, 'username_required', 'Choose a new username');
      if (wanted.toLowerCase() === 'watchtower') {
        return fail(400, 'username_default', 'Choose a username other than the default (watchtower)');
      }
    }
    if (wanted) {
      const problem = rename(a, wanted);
      if (problem) return fail(400, 'invalid_username', problem);
    }
    a.password = next;
    a.mustChange = false;
    return { status: 200, body: { ok: true, username: a.name } };
  }

  function logout(): Reply {
    user = null;
    twoStepDone = false;
    return { status: 200, body: { ok: true } };
  }

  /** About three hours before the request, and the newest 03:00 UTC before that, so the story always reads as a bad morning. */
  function degradedTimes(): { since: string; backupAt: string } {
    const since = new Date(Date.now() - 3 * 3_600_000);
    const backup = new Date(since);
    backup.setUTCHours(3, 0, 12, 0);
    if (backup > since) backup.setUTCDate(backup.getUTCDate() - 1);
    return { since: since.toISOString().replace(/\.\d+Z$/, 'Z'), backupAt: backup.toISOString().replace(/\.\d+Z$/, 'Z') };
  }

  function storageDoc(): Body {
    const doc: Body = { ...load('storage.json'), pending: s7.storage.pending, fullDetailPendingHours: s7.storage.pendingHours, recoveryPending: recovery };
    if (storageMode === 'unknown') {
      doc.health = {
        state: 'unknown',
        cause: null,
        since: null,
        note: 'Database health unknown: the start-up check ran out of time. WatchTower is saving normally and checks again next start.',
      };
    } else if (storageMode) {
      const t = degradedTimes();
      doc.health =
        storageMode === 'damaged'
          ? { state: 'damaged', cause: 'DAMAGED', since: t.since }
          : { state: 'degraded', cause: 'STOPPED_SAVING', since: t.since };
      doc.latestBackup = { at: t.backupAt, file: 'latest.db' };
    }
    return doc;
  }

  function live(): Body {
    const doc = load('live.json');
    if (storyMode === 'calm') {
      const latest = (doc.latest ?? {}) as Body;
      doc.latest = {
        ...latest,
        tps: 20,
        mspt: 18,
        players_online: 12,
        heap_mb: { used: 8745, max: 14336, pressure_pct: 61, after_gc_pct: 55 },
      };
    }
    if (diskMode === 'space') {
      // AMP host: the device lookup finds nothing, so there is no activity. Space and the write probe still report.
      delete doc.disk_io;
      const latest = (doc.latest ?? {}) as Body;
      doc.latest = { ...latest, disk_use_pct: 12, disk_free_gb: 149.9, disk_total_gb: 176.6, disk_mount: '/' };
      doc.disk_write_latency_ms = 4.2;
    }
    if (storageMode === 'damaged' || storageMode === 'stopped') doc.storage = { state: 'degraded', cause: storageMode, since: degradedTimes().since };
    return doc;
  }

  const ownerOnly = (): Reply | null =>
    isOwner() ? null : fail(403, 'Only the owner can change where records are kept.');

  function recoverRoute(body: Body): Reply {
    const denied = ownerOnly();
    if (denied) return denied;
    if (!['restore', 'new', 'json'].includes(String(body.action))) return fail(400, 'WatchTower could not read that request.');
    if (!storageMode || storageMode === 'unknown') return fail(409, 'The database is working. Recovery is only for a database with a problem.');
    if (recovery) return fail(409, 'A recovery is already waiting for the next restart.');
    recovery = String(body.action);
    return { status: 200, body: storageDoc() };
  }

  function cancelRoute(): Reply {
    const denied = ownerOnly();
    if (denied) return denied;
    // Like the server: cancel only undoes an engine switch, and the mock has none. A pending recovery stays.
    return fail(409, 'There is no switch waiting to cancel.');
  }

  const acked = new Map<string, { ackedAt: string; by: string }>(
    Object.entries((load('issues-acks.json').acknowledged_issues ?? {}) as Record<string, { ackedAt: string; by: string }>),
  );
  // Mirrors Java's OpsCacheWriter.applyIssueReview: only ack/un-ack calls in this session move a ledger row out of open.
  const ledgerReviewed = new Set<string>();
  const ackedDoc = () => ({ acknowledged_issues: Object.fromEntries(acked) });

  type CrashAckRec = { acked_at: string; ackedAt: string; by: string; category?: string; plain_english?: string };
  const crashAcks = new Map<string, CrashAckRec>(
    Object.entries((load('crashes-acks.json').acknowledged_crashes ?? {}) as Record<string, CrashAckRec>),
  );
  const bareCrashFile = (file: string): string =>
    file.startsWith('crash-reports/') ? file.slice('crash-reports/'.length) : file;
  const isCrashAcked = (file: string): boolean => {
    const bare = bareCrashFile(file);
    return crashAcks.has(bare) || crashAcks.has(`crash-reports/${bare}`);
  };
  const crashAcksDoc = () => ({
    acknowledged_crashes: Object.fromEntries(crashAcks),
    acknowledged_groups: (load('crashes-acks.json').acknowledged_groups ?? {}) as Record<string, unknown>,
  });

  type CrashMember = { file: string; time?: string; acknowledged: boolean; display_label: string; [k: string]: unknown };
  type CrashGroup = { fingerprint: string; unreviewed: number; count: number; members: CrashMember[]; [k: string]: unknown };
  type CrashesDoc = { count: number; unreviewed: number; unreviewed_groups: number; scanned_at: string; groups: CrashGroup[] };

  const MANY_EXTRA_GROUPS: CrashGroup[] = [
    {
      fingerprint: 'watchdog|distanthorizons|com.seibel.distanthorizons.core.generation|distanthorizons',
      label: 'Server froze while Distant Horizons generated terrain',
      failure_kind: 'watchdog',
      stall_mod_id: 'distanthorizons',
      count: 1,
      unreviewed: 1,
      first_at: '2026-10-31T03:40:12Z',
      last_at: '2026-10-31T03:40:12Z',
      incident_ids: [],
      members: [
        {
          file: 'crash-2026-10-31_03.40.12-server.txt',
          time: '2026-10-31T03:40:12Z',
          acknowledged: false,
          title: 'The server froze for 60 seconds while Distant Horizons generated far-away terrain',
          display_label: 'Server tick hang (Distant Horizons)',
          plain_english: 'One tick waited on Distant Horizons world generation for longer than 60 seconds.',
          category: 'watchdog',
          failure_kind: 'watchdog',
          confidence_label: 'High confidence',
          exception: 'java.lang.Error: ServerHangWatchdog detected that a single server tick took 60.00 seconds',
          primary_mod_id: 'distanthorizons',
          stall_mod_id: 'distanthorizons',
          watchdog_tick_ms: 60000,
          rule_id: 'crash.watchdog.distant_horizons',
          rule_source: 'builtin',
          rule_summary: 'Server thread stalled inside Distant Horizons generation.',
          fix_headline: 'Turn off Distant Horizons server world generation until a fix is out.',
          fix_headline_first: true,
          fix_steps: ['Turn off Distant Horizons world generation on the server.', 'Check the Distant Horizons changelog for a hang fix.'],
          fix_hints: ['The stuck thread was inside WorldGenerationQueue.runCurrentGenTasksUntilBusy.'],
          fix_plan: {
            chip_label: 'Server hang',
            chip_tone: 'warning',
            family: 'hang',
            filters: ['hang'],
            headline: 'Turn off Distant Horizons server world generation until a fix is out.',
            steps: ['Turn off Distant Horizons world generation on the server.', 'Check the Distant Horizons changelog for a hang fix.'],
          },
        },
      ],
    },
    {
      fingerprint: 'mod_runtime|farmersdelight|vectorwing.farmersdelight.CookingPotBlockEntity|farmersdelight',
      label: 'Farmer Delight cooking pot crash',
      failure_kind: 'mod_runtime',
      count: 1,
      unreviewed: 1,
      first_at: '2026-10-29T21:10:44Z',
      last_at: '2026-10-29T21:10:44Z',
      incident_ids: [],
      members: [
        {
          file: 'crash-2026-10-29_21.10.44-server.txt',
          time: '2026-10-29T21:10:44Z',
          acknowledged: false,
          title: 'A cooking pot crashed the server while ticking',
          display_label: 'Ticking block entity (Cooking pot)',
          plain_english: 'A cooking pot tried to cook a recipe that failed to load at start.',
          category: 'mod_runtime',
          failure_kind: 'mod_runtime',
          confidence_label: 'High confidence',
          exception: 'java.lang.NullPointerException: Cannot invoke Recipe.getResultItem() because recipe is null',
          primary_mod_id: 'farmersdelight',
          suspect_mod_id: 'farmersdelight',
          rule_id: 'crash.farmersdelight.cooking_pot',
          rule_source: 'builtin',
          rule_summary: 'Cooking pot ticked with null recipe.',
          ticking: { kind: 'block_entity', type: 'farmersdelight:cooking_pot', pos: '-144 71 388', player: false },
          fix_headline: 'Break the cooking pot at -144 71 388.',
          fix_headline_first: true,
          fix_steps: ['Break the cooking pot at -144 71 388.', 'Check broken recipes in Mods.'],
          fix_hints: ['Ticking block entity at -144 71 388.'],
          fix_plan: {
            chip_label: 'Mod crash',
            chip_tone: 'danger',
            family: 'mod',
            filters: ['mod'],
            headline: 'Break the cooking pot at -144 71 388.',
            steps: ['Break the cooking pot at -144 71 388.', 'Check broken recipes in Mods.'],
          },
        },
      ],
    },
  ];

  /** The third out of memory crash joins the existing group: one fingerprint, so the group has two reviewed reports and one new one. */
  const MANY_OOM_FINGERPRINT = 'host_resource|-|java.lang.OutOfMemoryError|-';
  const MANY_OOM_MEMBER: CrashMember = {
          file: 'crash-2026-10-31_18.52.00-server.txt',
          time: '2026-10-31T18:52:00Z',
          acknowledged: false,
          title: 'Java ran out of heap memory again, even with 14 GB',
          display_label: 'Out of heap memory',
          plain_english: 'The heap filled up at 18:52 tonight with 31 players on.',
          category: 'memory',
          failure_kind: 'host_resource',
          confidence_label: 'High confidence',
          exception: 'java.lang.OutOfMemoryError: Java heap space',
          rule_id: 'crash.jvm.oom_heap',
          rule_source: 'builtin',
          rule_summary: 'JVM threw OutOfMemoryError: Java heap space.',
          fix_headline: 'Take a spark heap summary while busy to find what holds memory.',
          fix_headline_first: true,
          fix_steps: ['Run /spark heapsummary while the server is busy.', 'Open the Spark page to inspect the heap summary.'],
          fix_hints: ['Heap limit was 14 GB at the time of the crash.'],
          fix_plan: {
            chip_label: 'Out of memory',
            chip_tone: 'danger',
            family: 'memory',
            filters: ['mem'],
            headline: 'Take a spark heap summary while busy to find what holds memory.',
            steps: ['Run /spark heapsummary while the server is busy.', 'Open the Spark page to inspect the heap summary.'],
          },
        };

  /** A start after each of the three extra crashes, so the page can say when the server was back. Same shape as activity.json. */
  const MANY_EXTRA_EVENTS = [
    { time: '2026-10-31T18:55:00Z', type: 'server_start', detail: 'Server started in 131.0 s', source: 'scan' },
    { time: '2026-10-31T03:44:00Z', type: 'server_start', detail: 'Server started in 129.0 s', source: 'scan' },
    { time: '2026-10-29T21:13:00Z', type: 'server_start', detail: 'Server started in 130.0 s', source: 'scan' },
  ];

  function crashesDoc(): CrashesDoc {
    const doc = load('crashes.json') as unknown as CrashesDoc;
    const baseGroups = doc.groups ?? [];
    const many = crashesMode === 'many';
    const groups = (many ? [...baseGroups, ...MANY_EXTRA_GROUPS] : baseGroups).map((g) => {
      const own = g.members ?? [];
      const joined = many && g.fingerprint === MANY_OOM_FINGERPRINT ? [MANY_OOM_MEMBER, ...own] : own;
      const members = joined.map((m) => ({ ...m, acknowledged: isCrashAcked(m.file) }));
      const unreviewed = members.filter((m) => !m.acknowledged).length;
      const lastAt = members.reduce((best, m) => (m.time && m.time > best ? m.time : best), String(g.last_at ?? ''));
      return { ...g, members, count: members.length, unreviewed, last_at: lastAt || g.last_at };
    });
    const count = groups.reduce((s, g) => s + g.count, 0);
    const unreviewed = groups.reduce((s, g) => s + g.unreviewed, 0);
    const unreviewed_groups = groups.filter((g) => g.unreviewed > 0).length;
    return { ...doc, count, unreviewed, unreviewed_groups, groups };
  }

  function crashCounts(): { unreviewed: number; unreviewed_groups: number } {
    const d = crashesDoc();
    return { unreviewed: d.unreviewed, unreviewed_groups: d.unreviewed_groups };
  }

  type OpsRow = { key: string; in_queue: boolean; ledger: boolean; status?: string; severity?: string; kind?: string };

  function opsRows(): OpsRow[] {
    const rows = (load('ops-cache.json').issues_list ?? []) as OpsRow[];
    return rows.map((r) =>
      r.ledger && ledgerReviewed.has(r.key) ? { ...r, in_queue: false, status: 'reviewed' } : r,
    );
  }

  /** A row is in the queue when the server put it there and it is either a ledger row (a reopened issue beats an old ack) or not acked. */
  function queueCount(): number {
    return opsRows().filter((r) => r.in_queue && (r.ledger || !acked.has(r.key))).length;
  }

  /** What the Issues page counts under Needs you: queued rows that are not plain info notes. The rail badge reads the same number. */
  function needsYouCount(): number {
    return opsRows().filter((r) => r.in_queue && (r.ledger || !acked.has(r.key)) && r.severity !== 'info').length;
  }

  /** What the rail Issues badge shows: the queue minus the one crash card, as the server counts it. */
  function badgeCount(): number {
    return opsRows().filter((r) => r.in_queue && (r.ledger || !acked.has(r.key)) && r.kind !== 'crash').length;
  }

  function opsDoc(): string {
    const doc = load('ops-cache.json') as { issues_list?: OpsRow[]; status?: Body; backups_live?: Body };
    if (backupsScenario) doc.backups_live = backupsScenarioState(backupsScenario).backups_live;
    if (storyMode === 'calm') {
      doc.issues_list = [];
      doc.status = {
        ...(doc.status ?? {}),
        grade: 'healthy',
        grade_word: 'Healthy',
        status: 'ok',
        open_issue_count: 0,
        needs_you_count: 0,
        reasons: [],
        unreviewed_crash_groups: 0,
        unreviewed_crashes: 0,
      };
      return JSON.stringify(doc);
    }
    const rows = opsRows();
    const cu = crashCounts();
    doc.issues_list = rows;
    if (doc.status) {
      doc.status.open_issue_count = rows.filter((r) => r.in_queue && (r.ledger || !acked.has(r.key))).length;
      doc.status.needs_you_count = needsYouCount();
      doc.status.issues_badge_count = badgeCount();
      doc.status.unreviewed_crash_groups = cu.unreviewed_groups;
      doc.status.unreviewed_crashes = cu.unreviewed;
    }
    return JSON.stringify(doc);
  }

  function metaDoc(): string {
    const text = metaDocBase();
    if (!backupsScenario) return text;
    return JSON.stringify({ ...(JSON.parse(text) as Body), ...backupsScenarioState(backupsScenario).meta });
  }

  function metaDocBase(): string {
    if (storyMode !== 'calm') return withCount('overview-meta.json');
    const doc = load('overview-meta.json') as Body & { status?: Body; scorecard?: Body; safe_restart?: Body };
    delete doc.lag_tldr;
    doc.status = {
      ...(doc.status ?? {}),
      grade: 'healthy',
      grade_word: 'Healthy',
      status: 'ok',
      open_issue_count: 0,
      needs_you_count: 0,
      reasons: [],
      unreviewed_crash_groups: 0,
      unreviewed_crashes: 0,
    };
    doc.safe_restart = {
      ...(doc.safe_restart ?? {}),
      verdict: 'ok',
      headline: 'Good time to restart',
      summary: 'No active blockers.',
      reasons: [],
      context: {
        ...((doc.safe_restart?.context as Body | undefined) ?? {}),
        players_online: 12,
        pregen_active: false,
      },
    };
    doc.scorecard = {
      ...(doc.scorecard ?? {}),
      grade: 'healthy',
      grade_word: 'Healthy',
      grade_reasons: [],
      crashes: { ...((doc.scorecard?.crashes as Body | undefined) ?? {}), unreviewed: 0 },
    };
    return JSON.stringify(doc);
  }

  function peekDoc(): string {
    if (storyMode !== 'calm') return withCount('issues-peek.json');
    const doc = load('issues-peek.json') as Body & { status?: Body };
    doc.lag_issues = [];
    doc.mod_issues = [];
    doc.log_stale = { active: false };
    doc.status = {
      ...(doc.status ?? {}),
      grade: 'healthy',
      grade_word: 'Healthy',
      status: 'ok',
      open_issue_count: 0,
      needs_you_count: 0,
      reasons: [],
      unreviewed_crash_groups: 0,
      unreviewed_crashes: 0,
    };
    return JSON.stringify(doc);
  }

  /** The file with the open and unreviewed crash counts the current acks give. The raw text goes out when nothing changed. */
  function withCount(name: string): string {
    const raw = fs.readFileSync(path.join(dir, name), 'utf8');
    const doc = JSON.parse(raw) as {
      status?: { open_issue_count?: number; needs_you_count?: number; issues_badge_count?: number; unreviewed_crashes?: number; unreviewed_crash_groups?: number };
      scorecard?: { crashes?: { unreviewed?: number } };
      crash_tldr?: { unreviewed?: number };
    };
    const n = queueCount();
    const needs = needsYouCount();
    const cu = crashCounts();
    if (
      !doc.status ||
      (doc.status.open_issue_count === n &&
        doc.status.needs_you_count === needs &&
        doc.status.issues_badge_count === badgeCount() &&
        doc.status.unreviewed_crashes === cu.unreviewed &&
        doc.status.unreviewed_crash_groups === cu.unreviewed_groups)
    ) {
      return raw;
    }
    doc.status.open_issue_count = n;
    doc.status.needs_you_count = needs;
    doc.status.issues_badge_count = badgeCount();
    doc.status.unreviewed_crashes = cu.unreviewed;
    doc.status.unreviewed_crash_groups = cu.unreviewed_groups;
    if (doc.scorecard?.crashes) doc.scorecard.crashes.unreviewed = cu.unreviewed;
    if (doc.crash_tldr) doc.crash_tldr.unreviewed = cu.unreviewed;
    return JSON.stringify(doc);
  }

  const reviewer = (): Reply | null => {
    if (!user) return expired();
    const why = issueWriteDenial(user, 'crashes.review');
    if (!why) return null;
    return fail(403, why, why === 'read_only_account' ? 'This account is read-only.' : 'This account cannot mark issues reviewed.');
  };

  function ackRoute(body: Body): Reply {
    const denied = reviewer();
    if (denied) return denied;
    const id = typeof body.id === 'string' ? body.id : '';
    if (!id) return fail(400, 'Missing id');
    if (body.reviewed === false) {
      acked.delete(id);
      ledgerReviewed.delete(id);
    } else {
      acked.set(id, { ackedAt: new Date().toISOString().replace(/\.[0-9]+Z$/, 'Z'), by: user!.name });
      ledgerReviewed.add(id);
    }
    return { status: 200, body: { ok: true, ...ackedDoc() } };
  }

  function ackAllRoute(body: Body): Reply {
    const denied = reviewer();
    if (denied) return denied;
    const ids = Array.isArray(body.ids) ? body.ids.filter((x): x is string => typeof x === 'string' && x !== '') : [];
    const at = new Date().toISOString().replace(/\.[0-9]+Z$/, 'Z');
    for (const id of ids) {
      acked.set(id, { ackedAt: at, by: user!.name });
      ledgerReviewed.add(id);
    }
    return { status: 200, body: { ok: true, acknowledged: ids.length, ...ackedDoc() } };
  }

  function softHangDumpRoute(reqUrl: string): Reply {
    if (!user) return expired();
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams.get('file')?.trim() ?? '';
    if (!q || q.includes('..') || q.includes('/') || q.includes('\\')) return fail(404, 'not_found');
    return { status: 200, body: { ok: true, file: q, content: 'Thread dump sample for preview.' } };
  }

  function suppressRoute(): Reply {
    if (!user) return expired();
    return user.role === 'viewer' ? fail(403, 'read_only_account', 'This account is read-only.') : { status: 200, body: { ok: true } };
  }

  const writer = (): Reply | null => {
    if (!user) return expired();
    return user.role === 'viewer' ? fail(403, 'read_only_account', 'This account is read-only.') : null;
  };

  const adminOnly = (): Reply | null => {
    if (!user) return expired();
    return user.role === 'viewer' ? fail(403, 'forbidden', 'This account cannot view raw logs or crash details.') : null;
  };

  function logsContentRoute(reqUrl: string): Reply {
    const denied = adminOnly();
    if (denied) return denied;
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const file = q.get('file')?.trim() ?? '';
    if (!file) return fail(400, 'missing_file', 'Missing file parameter');
    if (file.includes('..') || file.includes('/') || file.includes('\\') || !(file.endsWith('.log') || file.endsWith('.log.gz'))) {
      return fail(400, 'invalid_file', 'Invalid file');
    }
    const list = (load('logs-list.json').files ?? []) as Array<{ name: string }>;
    if (!list.some((f) => f.name === file)) return fail(404, 'not_found', 'Log file not found');
    // 2026-12-14-1.log carries the AMP beta.2 pack's real lines: registry-key spam, the Powergrid error, a stop and a start.
    const base = (file === '2026-12-14-1.log'
      ? readJson(path.join(dir, '..', 'fixtures', 'logs-content-amp.json'))
      : load('logs-content.json')) as { content: string };
    const fullText = file === 'latest.log' || file === '2026-12-14-1.log'
      ? base.content
      : `[21:30:00] [main/INFO]: Reading ${file}\n${base.content}`;
    const allLines = fullText.split('\n');
    const rawTail = Number(q.get('tail') ?? 2000);
    const tail = Number.isFinite(rawTail) ? (rawTail === 0 ? allLines.length : Math.max(1, Math.min(200000, Math.trunc(rawTail)))) : 2000;
    const sliced = allLines.slice(-tail);
    const content = sliced.join('\n');
    const truncated = sliced.length < allLines.length;
    const body: Body = {
      file,
      content,
      truncated,
      size: Buffer.byteLength(content, 'utf8'),
      lines: sliced.length,
    };
    if (truncated) body.notice = `Showing last ${sliced.length} lines.`;
    return { status: 200, body };
  }

  // GET /api/mods/log-lines?mod= (beta.5 task 1.2). create_things_and_misc has 6 lines, railways has 2,500 (cut to 2,000),
  // createcasing's start log has been rotated, any other mod gets 4 lines.
  function modLogLinesRoute(reqUrl: string): Reply {
    const denied = adminOnly();
    if (denied) return denied;
    const params = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const mod = params.get('mod')?.trim() ?? '';
    if (!mod) return fail(400, 'missing_mod', 'Missing mod parameter');
    const pointsAt = params.get('points_at')?.trim().toLowerCase() ?? '';
    if (pointsAt) return pointsAtLines(mod, pointsAt);
    if (mod === 'createcasing') return { status: 200, body: { mod, total: 0, truncated: false, log_missing: true, lines: [] } };
    const total = mod === 'create_things_and_misc' ? 6 : mod === 'railways' ? 2500 : 4;
    const shown = Math.min(total, 2000);
    const lines = Array.from({ length: shown }, (_v, i) => {
      const sec = 5 + Math.floor(i / 40);
      const time = `07:43:${String(sec % 60).padStart(2, '0')}`;
      const what = mod === 'railways' ? `loot table ${mod}:blocks/track_${i + 1}` : `recipe ${mod}:sequenced_assembly/item_${i + 1}`;
      return { time, level: 'ERROR', text: `[Worker-Main-3/ERROR] [net.minecraft.world.item.crafting.RecipeManager/]: Parsing error loading ${what}` };
    });
    return { status: 200, body: { mod, total, truncated: shown < total, log_missing: false, lines } };
  }

  // GET /api/mods/log-lines?mod=&points_at=<namespace> (beta.5): only the lines whose missing item belongs to that
  // namespace, each with its recipe file and missing item. The count is the mod's points_at row in ops-cache.json.
  // Files come from the entry's data_files for that namespace, repeated as the log repeats them; a namespace with no
  // kept file gets made-up recipe names. Same answer every time.
  function pointsAtLines(mod: string, ns: string): Reply {
    type Df = { file?: string; missing?: string };
    type Entry = { mod_id?: string; points_at?: Array<{ mod_id: string; lines: number }>; data_files?: Df[] };
    const entries = ((load('ops-cache.json') as { mod_log_errors?: { entries?: Entry[] } }).mod_log_errors?.entries ?? []);
    const entry = entries.find((e) => e.mod_id === mod && e.points_at);
    const total = entry?.points_at?.find((p) => p.mod_id.toLowerCase() === ns)?.lines ?? 0;
    let files: Array<{ file: string; missing: string }> = (entry?.data_files ?? [])
      .filter((d) => d.file && d.missing?.toLowerCase().startsWith(`${ns}:`))
      .map((d) => ({ file: d.file!, missing: d.missing! }));
    // More recipe names than the kept files, so a long list reads like a real one before it repeats.
    const woods = ['oak', 'spruce', 'birch', 'jungle', 'acacia', 'dark_oak', 'mangrove', 'cherry', 'maple', 'willow', 'pine', 'cedar'];
    const kinds = mod === 'railways' ? ['track', 'track_narrow', 'track_wide', 'casing', 'bogey', 'buffer'] : ['crafting', 'stonecutting', 'cutting'];
    for (const k of kinds) {
      for (const w of woods) {
        files.push(
          ns === mod.toLowerCase()
            ? { file: `data/${mod}/recipe/crafting/${k}_${w}.json`, missing: `${ns}:${k}_${w}` }
            : { file: `data/${mod}/recipe/${k}/${ns}_${w}.json`, missing: `${ns}:${w}_slab` },
        );
      }
    }
    const shown = Math.min(total, 2000);
    const lines = Array.from({ length: shown }, (_v, i) => {
      const f = files[i % files.length]!;
      const sec = 2 + Math.floor(i / 60);
      const time = `07:43:${String(sec % 60).padStart(2, '0')}`;
      const recipe = f.file.replace(/^data\/([^/]+)\/recipe\//, '$1:').replace(/\.json$/, '');
      const text = `[Worker-Main-3/ERROR] [net.minecraft.world.item.crafting.RecipeManager/]: Parsing error loading recipe ${recipe}: Unknown item '${f.missing}'`;
      return { time, level: 'ERROR', text, file: f.file, missing: f.missing };
    });
    return { status: 200, body: { mod, points_at: ns, total, truncated: shown < total, log_missing: false, lines } };
  }

  // POST /api/modrinth/cache/clear (beta.5 task 1.1): admin only, 409 while a scan runs, else starts the scan.
  function modrinthCacheClearRoute(p: Params): Reply {
    const denied = adminOnly();
    if (denied) return denied;
    if (p.modrinthOff) return fail(400, 'disabled', 'Modrinth lookup is disabled. Enable it in Settings.');
    if (modrinthScanTicks > 0) return fail(409, 'scan_running', 'A lookup is already running.');
    modrinthScanTicks = 2;
    return { status: 200, body: { result: 'ok', scan_started: true } };
  }

  function hasCrashFile(bare: string): boolean {
    if (bare.startsWith('external-kill-')) return true;
    return crashesDoc().groups.some((g) => g.members.some((m) => bareCrashFile(m.file) === bare));
  }

  function crashContextRoute(reqUrl: string): Reply {
    const denied = adminOnly();
    if (denied) return denied;
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const file = q.get('file')?.trim() ?? '';
    if (!file) return fail(400, 'missing_file', 'Missing file parameter');
    const bare = bareCrashFile(file);
    if (bare.includes('..') || bare.includes('/') || bare.includes('\\') || !hasCrashFile(bare)) {
      return fail(404, 'not_found', 'Crash report not found');
    }
    const rawMin = Number(q.get('minutes') ?? 10);
    const minutes = Number.isFinite(rawMin) ? Math.max(1, Math.min(60, Math.trunc(rawMin))) : 10;
    return { status: 200, body: { ...load('crashes-context.json'), file: bare, minutes } };
  }

  /** The HTML report file beside a crash text. Serves the sample page for the crash's kind from samples/fixtures/crash-page. */
  function crashPageRoute(reqUrl: string, res: ServerResponse): void {
    const denied = adminOnly();
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const bare = bareCrashFile(q.get('file')?.trim() ?? '');
    const member = crashesDoc().groups.flatMap((g) => g.members).find((m) => bareCrashFile(m.file) === bare);
    const reply = denied ?? (!bare ? fail(400, 'missing_file', 'Missing file parameter') : !member?.page_file ? fail(404, 'not_found', 'Crash page not found') : null);
    if (reply) return send(res, reply);
    res.statusCode = 200;
    res.setHeader('content-type', 'text/html; charset=utf-8');
    res.setHeader('content-disposition', `attachment; filename="${String(member!.page_file)}"`);
    const kind = String(member!.failure_kind ?? '');
    const sample = kind.startsWith('watchdog') ? 'watchdog' : kind === 'host_resource' ? 'oom' : 'mod-exception';
    res.end(fs.readFileSync(path.join(here, '..', '..', '..', 'samples', 'fixtures', 'crash-page', `${sample}.html`)));
  }

  function crashReportRoute(reqUrl: string): Reply {
    const denied = adminOnly();
    if (denied) return denied;
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const file = q.get('file')?.trim() ?? '';
    if (!file) return fail(400, 'missing_file', 'Missing file parameter');
    const bare = bareCrashFile(file);
    if (bare.includes('..') || bare.includes('/') || bare.includes('\\')) return fail(400, 'invalid_file', 'Invalid file');
    if (!hasCrashFile(bare)) return fail(404, 'not_found', 'Crash report not found');
    const base = load('crashes-report.json') as { file: string; content: string; size: number; truncated: boolean };
    if (bare === base.file) return { status: 200, body: base };
    const content = `---- Minecraft Crash Report ----\n// File: ${bare}\n\n${base.content.split('\n').slice(2).join('\n')}`;
    return { status: 200, body: { file: bare, content, size: Buffer.byteLength(content, 'utf8'), truncated: false } };
  }

  function crashAckRoute(body: Body): Reply {
    const denied = reviewer();
    if (denied) return denied;
    const file = typeof body.file === 'string' ? body.file.trim() : '';
    if (!file) return fail(400, 'Missing file');
    const bare = bareCrashFile(file);
    if (body.reviewed === false) {
      crashAcks.delete(bare);
      crashAcks.delete(`crash-reports/${bare}`);
    } else {
      const at = new Date().toISOString().replace(/\.[0-9]+Z$/, 'Z');
      const rec: CrashAckRec = { acked_at: at, ackedAt: at, by: user!.name };
      if (typeof body.category === 'string' && body.category) rec.category = body.category;
      if (typeof body.plain_english === 'string' && body.plain_english) rec.plain_english = body.plain_english;
      crashAcks.set(bare, rec);
    }
    return { status: 200, body: { ok: true, ...crashAcksDoc() } };
  }

  function crashAckAllRoute(body: Body): Reply {
    const denied = reviewer();
    if (denied) return denied;
    const fingerprint = typeof body.fingerprint === 'string' ? body.fingerprint.trim() : '';
    const scope = typeof body.scope === 'string' ? body.scope.trim().toLowerCase() : 'unreviewed';
    const doc = crashesDoc();
    const files: string[] = [];
    for (const g of doc.groups) {
      if (fingerprint && g.fingerprint !== fingerprint) continue;
      if (!fingerprint && scope !== 'unreviewed' && scope !== 'all') continue;
      for (const m of g.members) {
        if (m.acknowledged && (!fingerprint || scope !== 'all')) continue;
        files.push(bareCrashFile(m.file));
      }
    }
    const at = new Date().toISOString().replace(/\.[0-9]+Z$/, 'Z');
    for (const f of files) {
      crashAcks.set(f, { acked_at: at, ackedAt: at, by: user!.name });
    }
    return { status: 200, body: { ...crashesDoc(), ok: true, acknowledged: files.length, ...crashAcksDoc() } };
  }

  function crashScanRoute(): Reply {
    const denied = writer();
    if (denied) return denied;
    const doc = crashesDoc();
    const crashes = doc.groups.flatMap((g) =>
      g.members.map((m) => ({
        file: m.file,
        mtime: m.time ? Math.floor(Date.parse(m.time) / 1000) : 0,
        size: 1468,
        display_label: m.display_label,
      })),
    );
    return {
      status: 200,
      body: {
        scanned_at: '2026-10-31T21:46:00Z',
        new_count: 0,
        unreviewed: doc.unreviewed,
        crashes,
        refreshing: false,
      },
    };
  }

  function findClassRoute(body: Body): Reply {
    const denied = writer();
    if (denied) return denied;
    const cls = typeof body.class === 'string' ? body.class.trim() : '';
    if (!cls) return fail(400, 'class required');
    const includeNested = body.include_nested !== false;
    // Java (ForensicsFindService.matchesToJson) sends mod_id, jar, inner_path and source only. A class inside a
    // bundled jar reports inner_path as outer.jar!/nested/path (JarClassIndex reportPath); source is jar_entry_scan.
    const matches: Array<{ mod_id: string; jar: string; inner_path: string; source: string }> = [];
    for (const item of MOCK_FORENSICS_CLASS_CATALOG) {
      if (!includeNested && item.nested_path) continue;
      if (cls.startsWith(item.prefix) || (item.mod_id === 'create' && cls.includes('ContraptionCollider'))) {
        matches.push({
          mod_id: item.mod_id,
          jar: item.jar,
          inner_path: item.nested_path ? `${item.jar}!/${item.nested_path}` : cls.replace(/\./g, '/'),
          source: 'jar_entry_scan',
        });
      }
    }
    const message = matches.length === 1
      ? 'Found in 1 mod jar.'
      : matches.length > 1
        ? `Found in ${matches.length} mod jars.`
        : 'Not found in 146 installed mod jars.';
    return {
      status: 200,
      body: {
        query: cls,
        matches,
        index_built_at: '2026-10-31T21:30:00Z',
        truncated: false,
        from_cache: true,
        jar_count: 146,
        entry_count: 18420,
        refreshing: false,
        message,
      },
    };
  }

  const ACTIVITY_NOW_MS = Date.parse('2026-10-31T21:46:00Z');

  function activityDoc(hoursParam: number): Body {
    const hours = Number.isFinite(hoursParam) ? Math.max(1, Math.min(720, Math.trunc(hoursParam))) : 24;
    const cutoff = ACTIVITY_NOW_MS - hours * 3_600_000;
    const base = load('activity.json') as {
      events?: Array<{ time: string; [k: string]: unknown }>;
      incident_stories?: Array<{ started_at: string; ended_at: string; [k: string]: unknown }>;
    };
    const all = crashesMode === 'many' ? [...(base.events ?? []), ...MANY_EXTRA_EVENTS] : (base.events ?? []);
    const events = all.filter((e) => {
      const ts = Date.parse(e.time);
      return Number.isFinite(ts) && ts >= cutoff;
    }).sort((x, y) => Date.parse(y.time) - Date.parse(x.time));
    const incident_stories = (base.incident_stories ?? []).filter((s) => {
      const ts = Date.parse(s.ended_at || s.started_at);
      return Number.isFinite(ts) && ts >= cutoff;
    });
    return { events, hours, count: events.length, incident_stories };
  }

  function activityRoute(reqUrl: string): Reply {
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const rawHours = Number(q.get('hours') ?? 24);
    return { status: 200, body: activityDoc(rawHours) };
  }

  function activityScanRoute(): Reply {
    const denied = writer();
    if (denied) return denied;
    const doc = activityDoc(24) as { events: unknown[] };
    return {
      status: 200,
      body: { scanned_at: '2026-10-31T21:46:00Z', new_count: 0, events: doc.events, refreshing: false },
    };
  }

  function incidentPinRoute(body: Body): Reply {
    const denied = writer();
    if (denied) return denied;
    const note = typeof body.note === 'string' ? body.note.trim() : '';
    const id = 'inc-manual-2026-10-31-2146';
    return {
      status: 200,
      body: {
        id,
        incident: {
          id,
          created_at: '2026-10-31T21:46:00Z',
          source: 'manual',
          note: note || 'Pinned from Activity',
          author: user!.name,
        },
      },
    };
  }

  let savedBaseline: Body | null = null;
  let digestHistory: Array<Body> | null = null;
  type SparkEntry = {
    source_path: string;
    source_file: string;
    source_kind: string;
    captured_at: string;
    mtime: string;
    size_bytes: number;
    fresh: boolean;
    auto_captured: boolean;
  };
  let sparkProfilesState: SparkEntry[] | null = null;
  let sparkImportSeq = 0;

  const ensureDigestHistory = (): Array<Body> => {
    if (!digestHistory) {
      const doc = load('weekly-digest.json') as { history?: Array<Body> };
      digestHistory = [...(doc.history ?? [])];
    }
    return digestHistory;
  };

  const ensureSparkProfiles = (): SparkEntry[] => {
    if (!sparkProfilesState) {
      const doc = load('spark-profiles.json') as { profiles?: SparkEntry[] };
      sparkProfilesState = [...(doc.profiles ?? [])];
    }
    return sparkProfilesState;
  };

  function downsamplePoints<T>(arr: T[], maxPoints: number): T[] {
    if (arr.length <= maxPoints) return arr;
    if (maxPoints <= 1) return arr.slice(-1);
    const out: T[] = [];
    const step = (arr.length - 1) / (maxPoints - 1);
    for (let i = 0; i < maxPoints; i++) {
      out.push(arr[Math.round(i * step)]!);
    }
    return out;
  }

  function samplesRoute(reqUrl: string): Reply {
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const rawHours = q.get('hours');
    const rawMin = q.get('minutes');
    const minutes = Math.max(
      1,
      Math.min(
        43200,
        Math.trunc(rawMin !== null ? Number(rawMin) || 60 : (Number(rawHours) || 24) * 60),
      ),
    );
    const maxPoints = Math.max(10, Math.min(10000, Math.trunc(Number(q.get('max_points') ?? 2000) || 2000)));
    const base = load('samples.json') as Record<string, unknown>;
    const out: Record<string, unknown> = { minutes, max_points: maxPoints };
    if (historyMode === 'amp' && minutes <= 60) {
      // Buckets as the server will send them: v and avg are the bucket average, max the peak. Times move so the newest bucket is now.
      const amp = load(path.join('..', 'fixtures', 'amp-live-history.json')) as unknown as { _end: string; series: Record<string, Array<{ t: string }>> };
      const shift = Math.floor(Date.now() / 10_000) * 10_000 - Date.parse(amp._end);
      const from = Date.now() - minutes * 60_000;
      for (const [k, list] of Object.entries(amp.series)) {
        out[k] = list.map((p) => ({ ...p, t: new Date(Date.parse(p.t) + shift).toISOString().replace('.000Z', 'Z') })).filter((p) => Date.parse(p.t) >= from);
      }
      out.bucket_sec = 10;
      return { status: 200, body: out };
    }
    const dropActivity = diskMode === 'space';
    const endMs = Date.parse('2026-10-31T21:45:30Z');
    for (const [k, v] of Object.entries(base)) {
      if (!Array.isArray(v)) continue;
      if (dropActivity && (k === 'disk_read_mb_s' || k === 'disk_write_mb_s')) continue;
      const pts = (dropActivity && k === 'disk_use_pct' ? (v as Array<{ t: string; v: number }>).map((p) => ({ ...p, v: 12 })) : v) as Array<{ t: string; v: number }>;
      if (k === 'players' && minutes > 60 && minutes <= 1440) {
        // The Players board: one point an hour for today, 00:00 to 21:00. Hours 22 and 23 have no points yet.
        const day = Date.parse('2026-10-31T00:00:00Z');
        const from = endMs - minutes * 60_000;
        out[k] = BOARD_HOURLY.slice(0, 22)
          .map((val, h) => ({ t: new Date(day + h * 3600_000).toISOString().replace('.000Z', 'Z'), v: val }))
          .filter((p) => Date.parse(p.t) >= from);
        continue;
      }
      if (minutes <= 60) {
        out[k] = downsamplePoints(pts.slice(-Math.min(pts.length, minutes)), maxPoints);
      } else {
        const count = Math.min(maxPoints, 180);
        const startMs = endMs - minutes * 60_000;
        const firstVal = pts[0]?.v ?? 0;
        const lastVal = pts[pts.length - 1]?.v ?? firstVal;
        const span: Array<{ t: string; v: number }> = [];
        for (let i = 0; i < count; i++) {
          const ts = new Date(startMs + ((endMs - startMs) * i) / Math.max(1, count - 1))
            .toISOString()
            .replace('.000Z', 'Z');
          const ratio = i / Math.max(1, count - 1);
          const val = i === count - 1 ? lastVal : Number((firstVal + (lastVal - firstVal) * Math.pow(ratio, 3)).toFixed(2));
          span.push({ t: ts, v: val });
        }
        out[k] = span;
      }
    }
    // The server sends every point as a bucket: v and avg the average, max the peak, and bucket_sec the width. These
    // series hold one reading a bucket, so the three agree.
    const tpsPts = out.tps as Array<{ t: string }> | undefined;
    out.bucket_sec = tpsPts && tpsPts.length > 1 ? Math.max(1, Math.round((Date.parse(tpsPts[1].t) - Date.parse(tpsPts[0].t)) / 1000)) : 60;
    for (const [k, v] of Object.entries(out)) {
      if (!Array.isArray(v)) continue;
      out[k] = (v as Array<{ t: string; v: number; avg?: number; max?: number }>).map((p) => ({ ...p, avg: p.avg ?? p.v, max: p.max ?? p.v }));
    }
    return { status: 200, body: out };
  }

  function performanceDashboardRoute(reqUrl: string): Reply {
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const win = q.get('window') === '30d' ? '30d' : '7d';
    const doc = load('performance-dashboard.json') as Body;
    if (win === '30d') {
      doc.window = '30d';
      doc.hours = 720;
      doc.data_hours = 720;
      const pc = doc.period_compare as Body | undefined;
      if (pc) pc.window = '30d';
      const wpc = doc.world_pressure_compare as Body | undefined;
      if (wpc) wpc.window = '30d';
      const rs = doc.ram_sizing as Body | undefined;
      if (rs) {
        rs.window = '30d';
        rs.span_days = 30;
      }
    }
    if (savedBaseline) {
      doc.baseline_regression = savedBaseline;
    }
    return { status: 200, body: doc };
  }

  function performanceRollupsRoute(reqUrl: string): Reply {
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const rawHours = Number(q.get('hours') ?? 24);
    const hours = Number.isFinite(rawHours) ? Math.max(1, Math.min(2160, Math.trunc(rawHours))) : 24;
    const doc = load('performance-rollups.json') as Body & { rows?: unknown[] };
    const stored = Array.isArray(doc.rows) ? (doc.rows as Body[]) : [];
    // The fixture days are fixed in October. Move them so the last one is today and the rest count back from it.
    const lastTs = stored.length > 0 ? Date.parse(String(stored[stored.length - 1]!.ts)) : NaN;
    const dayShift = Number.isFinite(lastTs) ? Math.floor((Date.now() - lastTs) / 86_400_000) * 86_400_000 : 0;
    const rows = stored.map((r) => (typeof r.ts === 'string' && dayShift > 0 ? { ...r, ts: new Date(Date.parse(r.ts) + dayShift).toISOString() } : r));
    const sliced = hours <= 24 ? rows.slice(-2) : hours <= 168 ? rows.slice(-7) : rows;
    return { status: 200, body: { ...doc, hours, rows: sliced } };
  }

  function performanceBaselineRoute(body: Body): Reply {
    const denied = writer();
    if (denied) return denied;
    const action = body.action === undefined ? 'set_now' : String(body.action);
    if (action !== 'set_now') return fail(400, 'unsupported action');
    const dash = load('performance-dashboard.json') as { baseline_regression?: Body };
    const current = (dash.baseline_regression?.current_metrics as Body | undefined) ?? {
      sample_minutes: 1440,
      tps_p50: 19.8,
      tps_p95: 20.0,
      mspt_p50: 41.0,
      mspt_p95: 55.5,
      heap_pressure_pct_p50: 69.0,
      heap_pressure_pct_p95: 81.0,
      players_peak: 34,
    };
    const nextReg: Body = {
      active: false,
      can_set_baseline: true,
      has_baseline: true,
      baseline_captured_at: '2026-10-31T21:46:00Z',
      baseline_source: 'manual',
      thin_baseline: false,
      severity: 'ok',
      threshold_pct: 15,
      label: 'Running close to your baseline',
      detail: 'Current tick time and heap pressure match the baseline saved at 21:46.',
      baseline_metrics: { ...current },
      current_metrics: { ...current },
      deltas_pct: { mspt_p95: 0, heap_pressure_pct_p95: 0, tps_p50: 0 },
    };
    savedBaseline = nextReg;
    return {
      status: 200,
      body: {
        ok: true,
        baseline: { captured_at: '2026-10-31T21:46:00Z', source: 'manual', metrics: current },
        baseline_regression: nextReg,
      },
    };
  }

  function performanceExportRoute(reqUrl: string, res: ServerResponse): void {
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const fmt = q.get('format') ?? 'csv';
    if (fmt !== 'csv') {
      res.statusCode = 400;
      res.setHeader('content-type', 'text/plain; charset=utf-8');
      res.end('Unsupported format');
      return;
    }
    const win = q.get('window') === '30d' ? '30d' : '7d';
    const dash = load('performance-dashboard.json') as {
      player_bins?: Array<{ players_band: string; minutes: number; mspt_avg: number; tps_avg: number }>;
    };
    const lines = ['players_band,minutes,mspt_avg,tps_avg'];
    for (const b of dash.player_bins ?? []) {
      lines.push(`${b.players_band},${b.minutes},${b.mspt_avg},${b.tps_avg}`);
    }
    res.statusCode = 200;
    res.setHeader('content-type', 'text/csv; charset=utf-8');
    res.setHeader('content-disposition', `attachment; filename="watchtower-performance-${win}.csv"`);
    res.end(lines.join('\n') + '\n');
  }

  function weeklyDigestGetRoute(): Reply {
    return {
      status: 200,
      body: {
        updated_at: '2026-10-31T21:46:00Z',
        history: ensureDigestHistory(),
      },
    };
  }

  function weeklyDigestPostRoute(body: Body): Reply {
    const denied = writer();
    if (denied) return denied;
    if (body.action !== 'generate_now') {
      return { status: 400, body: { ok: false, error: 'unsupported action' } };
    }
    const hist = ensureDigestHistory();
    const created: Body = {
      id: `digest-2026-10-31-manual-${hist.length + 1}`,
      generated_at: '2026-10-31T21:46:00Z',
      period_start: '2026-10-24T21:46:00Z',
      period_end: '2026-10-31T21:46:00Z',
      window_days: 7,
      trigger: 'manual',
      grade: 'degraded',
      grade_prev: 'good',
      grade_trend: 'down',
      grade_word: 'Degraded',
      headline: '1 crash report from 30 Oct still needs a look, so the server grade is Degraded. 1 new crash this week.',
      summary: '1 crash report from 30 Oct still needs a look, so the server grade is Degraded. 1 new crash this week.',
      lines: [
        { area: 'crashes', text: '1 not reviewed yet, 1 new this week, blamed on Create', number: 1 },
        { area: 'performance', text: 'Tick time averaged 41 ms, up 14% on last week, 48 slow minutes', number: 41 },
        { area: 'mods', text: '3 updated', number: 3 },
      ],
      top_action: { code: 'crash.unreviewed', severity: 'warning', message: 'Review the crash report on the Crashes page.', tab_link: 'crashes' },
      crashes: { count: 1, top_mod_id: 'create', top_mod_count: 1 },
      disk: { use_pct: 61.3, days_until_full: 19.2, growth_gb_7d_est: 140.7 },
      mods: { added: 0, changed: 3, removed: 0 },
      performance: {
        low_tps_minutes: 48,
        low_tps_minutes_prior: 21,
        mspt_avg: 41,
        mspt_avg_prior: 36,
        mspt_delta_pct: 14,
        sample_minutes: 10080,
        sample_minutes_prior: 10080,
        trend: 'worse',
      },
    };
    hist.unshift(created);
    return { status: 200, body: { ok: true, digest: created, refreshing: false } };
  }

  function sparkProfilesRoute(): Reply {
    const base = load('spark-profiles.json');
    return { status: 200, body: { ...base, profiles: ensureSparkProfiles() } };
  }

  function buildSparkProfileDoc(entry: SparkEntry): Body {
    const base = load('spark-profile.json') as { spark_profile: Body };
    const p = base.spark_profile;
    const cloned: Body = {
      ...p,
      captured_at: entry.captured_at,
      fresh: entry.fresh,
      source_file: entry.source_file,
      source_kind: entry.source_kind,
      source_path: entry.source_path,
    };
    return { spark_profile: applySparkVariant(entry.source_file, cloned) };
  }

  function sparkProfileRoute(reqUrl: string): Reply {
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const target = q.get('path')?.trim() ?? '';
    if (!target) return fail(400, 'missing_path', 'Missing path parameter');
    const entry = ensureSparkProfiles().find((p) => p.source_path === target);
    if (!entry) return fail(404, 'profile_not_found', 'Spark profile not found');
    return { status: 200, body: buildSparkProfileDoc(entry) };
  }

  function sparkTreeRoute(reqUrl: string): Reply {
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const target = q.get('path')?.trim() ?? '';
    if (!target) return fail(400, 'missing_path', 'Missing path parameter');
    const entry = ensureSparkProfiles().find((p) => p.source_path === target);
    if (!entry) return fail(404, 'profile_not_found', 'Spark profile not found');
    const doc = load('spark-tree.json');
    const rawMax = Number(q.get('max_nodes') ?? 250000);
    const maxNodes = Number.isFinite(rawMax) ? Math.max(25, Math.min(250000, Math.trunc(rawMax))) : 250000;
    return { status: 200, body: { ...doc, source_path: entry.source_path, max_nodes: maxNodes } };
  }

  function sparkSourceDeltas(bDoc: Body, tDoc: Body): Body[] {
    const own = (d: Body) => new Map(((d.source_rollups as Body[]) ?? []).map((r) => [String(r.mod_id), Number(r.own_pct)]));
    const b = own(bDoc);
    const t = own(tDoc);
    return [...t.keys()].map((id) => ({ source_id: id, baseline_own_pct: b.get(id) ?? 0, target_own_pct: t.get(id) ?? 0, delta_own_pct: Number(((t.get(id) ?? 0) - (b.get(id) ?? 0)).toFixed(1)) }));
  }

  function sparkCompareRoute(reqUrl: string): Reply {
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const baselinePath = q.get('baseline')?.trim() ?? '';
    const targetPath = q.get('target')?.trim() ?? '';
    if (!baselinePath || !targetPath) return fail(400, 'missing_profile', 'Missing baseline or target profile');
    const list = ensureSparkProfiles();
    const baseEntry = list.find((p) => p.source_path === baselinePath);
    const targetEntry = list.find((p) => p.source_path === targetPath);
    if (!baseEntry || !targetEntry) return fail(404, 'profile_not_found', 'Spark profile not found');
    const bDoc = (buildSparkProfileDoc(baseEntry).spark_profile as Body);
    const tDoc = (buildSparkProfileDoc(targetEntry).spark_profile as Body);
    const bCtx = bDoc.context as Record<string, number>;
    const tCtx = tDoc.context as Record<string, number>;
    const delta = (a: number, b: number) => ({ baseline: a, target: b, delta: Number((b - a).toFixed(2)) });
    return {
      status: 200,
      body: {
        compatible: true,
        normalization: 'share_and_capture_context',
        warnings: [],
        baseline: {
          source_path: baseEntry.source_path,
          captured_at: baseEntry.captured_at,
          mode: 'execution',
          thread_scope: 'Server thread',
          duration_ms: 300000,
          tps: bCtx.tps_1m,
          mspt_p95_ms: bCtx.mspt_p95_1m,
        },
        target: {
          source_path: targetEntry.source_path,
          captured_at: targetEntry.captured_at,
          mode: 'execution',
          thread_scope: 'Server thread',
          duration_ms: 300000,
          tps: tCtx.tps_1m,
          mspt_p95_ms: tCtx.mspt_p95_1m,
        },
        deltas: {
          tps: delta(bCtx.tps_1m, tCtx.tps_1m),
          mspt_p95_ms: delta(bCtx.mspt_p95_1m, tCtx.mspt_p95_1m),
          players: delta(bCtx.players, tCtx.players),
          entities: delta(bCtx.world_entities, tCtx.world_entities),
        },
        source_deltas: sparkSourceDeltas(bDoc, tDoc),
        config_deltas: [],
      },
    };
  }

  function sparkImportRoute(reqUrl: string, body: Body): Reply {
    const denied = writer();
    if (denied) return denied;
    const rawUrl = typeof body.url === 'string' ? body.url.trim() : '';
    if (!rawUrl || !/^https?:\/\//i.test(rawUrl)) {
      return fail(400, 'invalid_spark_url', 'Enter a valid Spark viewer URL.');
    }
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    if (q.get('sparkOff') === '1' || rawUrl.toLowerCase().includes('refuse')) {
      return fail(403, 'turned_off', 'Internet lookups are turned off in Sources.');
    }
    sparkImportSeq += 1;
    const slug = rawUrl.split('/').filter(Boolean).pop()?.replace(/[^a-zA-Z0-9_-]/g, '') || `import-${sparkImportSeq}`;
    const file = `imported-${slug}.json`;
    const entry: SparkEntry = {
      source_path: `watchtower/spark-upload/${file}`,
      source_file: file,
      source_kind: 'spark_import',
      captured_at: '2026-10-31T21:46:00Z',
      mtime: '2026-10-31T21:46:00Z',
      size_bytes: 204800,
      fresh: true,
      auto_captured: false,
    };
    ensureSparkProfiles().unshift(entry);
    return { status: 200, body: { ok: true, source_path: entry.source_path, entry } };
  }

  function sparkUploadRoute(reqUrl: string, raw: Buffer): Reply {
    const denied = writer();
    if (denied) return denied;
    if (raw.length === 0) return fail(400, 'empty_upload', 'Uploaded file is empty.');
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const rawName = (q.get('name') ?? 'uploaded.sparkprofile').trim().replace(/[^a-zA-Z0-9._-]/g, '_');
    const file = rawName || 'uploaded.sparkprofile';
    const entry: SparkEntry = {
      source_path: `watchtower/spark-upload/${file}`,
      source_file: file,
      source_kind: 'spark_upload',
      captured_at: '2026-10-31T21:46:00Z',
      mtime: '2026-10-31T21:46:00Z',
      size_bytes: raw.length,
      fresh: true,
      auto_captured: false,
    };
    ensureSparkProfiles().unshift(entry);
    return { status: 201, body: { ok: true, source_path: entry.source_path, entry } };
  }

  // ---- Stage 6: Mods, Modrinth, Configs, Mutate, Forensics ----

  type MockMod = {
    id: string;
    display_name?: string;
    version?: string;
    jar_file?: string;
    disabled?: boolean;
    side_score?: string;
    modrinth_project_id?: string;
    modrinth_outdated?: boolean;
    modrinth_compatible_version_id?: string;
    modrinth_compatible_version_number?: string;
    world_risk?: { high?: boolean; level?: string; reasons?: string[] };
    dependencies?: Array<{ modId: string; type?: string; mandatory?: boolean }>;
    [k: string]: unknown;
  };
  type MockBackup = {
    backup_id: string;
    mod_id: string;
    jar_basename: string;
    swapped_in_basename?: string;
    created_at: string;
    relative_dir: string;
    from_version: string;
    to_version: string;
    sha512: string;
    job_id: string;
    actor_id: string;
    actor_name: string;
    kind: string;
  };
  type MockJobStep = {
    mod_id: string;
    jar_basename?: string;
    project_id?: string;
    version_id: string;
    state: string;
    backup_id?: string;
    error?: string;
    error_code?: string;
  };
  type MockMutateJob = {
    id: string;
    kind: 'swap' | 'batch_swap' | 'install' | 'quarantine' | 'undo';
    state: 'queued' | 'fetching' | 'verifying' | 'checking' | 'backing_up' | 'applying' | 'done' | 'failed' | 'cancelled';
    created_at: string;
    updated_at: string;
    actor_id: string;
    actor_name: string;
    mod_id?: string;
    jar_basename?: string;
    project_id?: string;
    version_id?: string;
    backup_id?: string;
    impact_fingerprint?: string;
    continue_on_failure?: boolean;
    error?: string;
    error_code?: string;
    steps: MockJobStep[];
    requirements_problems?: Array<{
      kind: string;
      source_mod_id: string;
      source_name: string;
      source_version: string;
      target_mod_id: string;
      target_name: string;
      required_range: string;
      installed_version: string;
      message: string;
    }>;
    suggested_additions?: Array<{
      mod_id: string;
      display_name: string;
      jar_basename: string;
      current_version: string;
      project_id: string;
      version_id: string;
      version_number: string;
      impact_fingerprint: string;
      needed_by: string[];
    }>;
  };

  let modrinthScanTicks = 0;
  let modsState: MockMod[] | null = null;
  let modsStateDirty = false;
  let backupsState: MockBackup[] | null = null;
  // Jade is an Updates row: its jar is already swapped in and waiting for a restart, so the preview shows the Pending restart tag.
  const restartJars: string[] = ['Jade-1.21.1-NeoForge-15.10.0.jar'];
  const mutateJobs = new Map<string, { job: MockMutateJob; pollStep: number; applied: boolean }>();
  // A finished update the Mod history row can reopen (View result).
  mutateJobs.set('mut_20261031_create', {
    pollStep: 6,
    applied: true,
    job: {
      id: 'mut_20261031_create',
      kind: 'swap',
      state: 'done',
      created_at: '2026-10-31T18:09:40Z',
      updated_at: '2026-10-31T18:10:00Z',
      actor_id: 'ella',
      actor_name: 'ella',
      mod_id: 'create',
      jar_basename: 'create-1.21.1-6.0.10.jar',
      backup_id: 'bak-2026-10-31-181000-create',
      steps: [{ mod_id: 'create', version_id: 'v6010', state: 'done', backup_id: 'bak-2026-10-31-181000-create' }],
    },
  });
  let activeMutateJobId: string | null = null;
  let mutateSeq = 0;
  const configFiles = new Map<string, MockConfigEntry>(
    createInitialConfigFiles().map((entry) => [entry.path, entry]),
  );
  const configBackups = new Map<string, string>();

  function ensureMods(): MockMod[] {
    if (!modsState) {
      const rep = load('reports-latest.json') as { facts?: { optional?: { mods?: MockMod[] } } };
      modsState = structuredClone(rep.facts?.optional?.mods ?? []);
    }
    return modsState;
  }

  function ensureBackups(): MockBackup[] {
    if (!backupsState) {
      const raw = load('mods-mutate-backups.json') as { backups?: MockBackup[] };
      backupsState = structuredClone(raw.backups ?? []);
    }
    return backupsState;
  }

  function reportsLatestDoc(): string {
    if (!modsStateDirty) return JSON.stringify(load('reports-latest.json'));
    const rep = load('reports-latest.json') as {
      facts?: { optional?: { mods?: MockMod[]; modrinth_updates?: Array<{ mod_id: string }> } };
    };
    if (rep.facts?.optional) {
      rep.facts.optional.mods = ensureMods();
    }
    return JSON.stringify(rep);
  }

  function capGate(cap: string, deniedMessage: string): Reply | null {
    if (!user) return expired();
    const why = issueWriteDenial(user, cap);
    if (!why) return null;
    return fail(403, why, why === 'read_only_account' ? 'This account is read-only.' : deniedMessage);
  }

  function recordRestartJar(jarName: string): void {
    if (jarName && !restartJars.includes(jarName)) restartJars.push(jarName);
  }

  function modrinthStatusRoute(): Reply {
    const base = load('modrinth-status.json');
    if (modrinthScanTicks <= 0) return { status: 200, body: base };
    modrinthScanTicks -= 1;
    if (modrinthScanTicks > 0) {
      return {
        status: 200,
        body: {
          ...base,
          running: true,
          success: null,
          stage: 'lookup',
          stage_label: 'Looking up Modrinth',
          stage_detail: 'Checking 73 / 146 jars',
          progress: { done: 73, total: 146 },
          batch: { index: 1, count: 2, size: 128 },
          eta_seconds: 6,
          error: null,
        },
      };
    }
    return { status: 200, body: base };
  }

  function modrinthScanRoute(p: Params): Reply {
    const denied = writer();
    if (denied) return denied;
    if (p.modrinthOff) {
      return {
        status: 400,
        body: { status: 'disabled', enabled: false, error: 'Modrinth lookup is disabled. Enable it in Settings.' },
      };
    }
    if (modrinthScanTicks > 0) {
      return { status: 409, body: { status: 'already_running', running: true } };
    }
    modrinthScanTicks = 2;
    return {
      status: 202,
      body: {
        status: 'started',
        running: true,
        enabled: true,
        stage: 'prepare',
        stage_label: 'Preparing Modrinth scan',
      },
    };
  }

  function modsScanRoute(): Reply {
    const denied = writer();
    if (denied) return denied;
    const ops = load('ops-cache.json') as {
      mod_log_errors?: { entries?: unknown[] };
      running_mods?: { mods?: unknown[] };
    };
    const errors = ops.mod_log_errors?.entries ?? [];
    const running = ops.running_mods?.mods ?? [];
    return {
      status: 200,
      body: {
        scanned_at: '2026-10-31T21:46:00Z',
        mod_error_count: errors.length,
        running_mod_count: running.length,
        mod_log_errors: errors,
        running_mods: running,
        kubejs_failures: [],
        refreshing: false,
      },
    };
  }

  function disableEnableRoute(body: Body, disable: boolean): Reply {
    const denied = capGate('mods.disable', 'This account cannot disable or enable mods.');
    if (denied) return denied;
    if (activeMutateJobId) return fail(409, 'mutate_busy', 'A mod jar change is running');
    const jar = typeof body.jar === 'string' ? body.jar.trim() : '';
    if (!jar || jar.includes('..') || jar.includes('/') || jar.includes('\\')) {
      return fail(400, 'invalid_jar', 'Jar must be a top-level file under mods/');
    }
    const mods = ensureMods();
    const bare = jar.endsWith('.disabled') ? jar.slice(0, -'.disabled'.length) : jar;
    const target = mods.find((m) => m.jar_file === jar || m.jar_file === bare || m.jar_file === `${bare}.disabled`);
    if (!target || !target.jar_file) return fail(404, 'not_found', `Jar not found: ${jar}`);
    const risk = target.world_risk ?? { high: target.id === 'create', level: target.id === 'create' ? 'high' : 'none', reasons: target.id === 'create' ? ['world_dimension_folders:create'] : [] };
    if (disable && (risk.high || risk.level === 'high') && body.confirm_world_risk !== true) {
      return {
        status: 400,
        body: { ok: false, error: 'world_risk_confirm_required', world_risk: risk },
      };
    }
    const jarBefore = target.jar_file;
    const jarAfter = disable
      ? (jarBefore.endsWith('.disabled') ? jarBefore : `${jarBefore}.disabled`)
      : (jarBefore.endsWith('.disabled') ? jarBefore.slice(0, -'.disabled'.length) : jarBefore);
    target.jar_file = jarAfter;
    target.disabled = disable;
    modsStateDirty = true;
    recordRestartJar(jarAfter);
    return {
      status: 200,
      body: { ok: true, jar_before: jarBefore, jar_after: jarAfter, world_risk: risk },
    };
  }

  function modsHistoryRoute(reqUrl: string): Reply {
    const params = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const sourceFilter = (params.get('source') ?? '').trim().toLowerCase();
    const modFilter = (params.get('mod_id') ?? '').trim().toLowerCase();
    const limitRaw = Number(params.get('limit') ?? '0');

    const baseEntries = [
      {
        id: 'mh-2026-10-31-01',
        at: '2026-10-31T18:10:00Z',
        source: 'watchtower',
        action: 'update',
        actor: 'ella',
        job_id: 'mut_20261031_create',
        summary: 'Updated Create via WatchTower safe update',
        items: [
          {
            kind: 'updated',
            mod_id: 'create',
            display_name: 'Create',
            jar: 'create-1.21.1-6.0.10.jar',
            prev_jar: 'create-1.21.1-6.0.6.jar',
            version: '6.0.10',
            prev_version: '6.0.6',
            backup_id: 'bak-2026-10-31-181000-create',
            backup_kind: 'swap',
            undoable: true,
          },
        ],
        detail: 'Updated Create via WatchTower safe update',
        backup_id: 'bak-2026-10-31-181000-create',
        backup_kind: 'swap',
        undoable: true,
        jars: [
          {
            change: 'updated',
            mod_id: 'create',
            display_name: 'Create',
            from_jar: 'create-1.21.1-6.0.6.jar',
            from_version: '6.0.6',
            to_jar: 'create-1.21.1-6.0.10.jar',
            to_version: '6.0.10',
          },
        ],
      },
      {
        id: 'mh-2026-10-28-02',
        at: '2026-10-28T11:42:00Z',
        source: 'manual',
        action: 'manual_scan',
        detail: 'Added FerriteCore on disk',
        undoable: false,
        jars: [
          {
            change: 'added',
            mod_id: 'ferritecore',
            display_name: 'FerriteCore',
            jar: 'ferritecore-7.0.2-neoforge.jar',
            version: '7.0.2',
          },
        ],
      },
    ];

    let entries = baseEntries.filter((e) => {
      if (sourceFilter && e.source !== sourceFilter) return false;
      if (modFilter && !e.jars.some((j) => j.mod_id.toLowerCase() === modFilter)) return false;
      return true;
    });
    const total = entries.length;
    if (Number.isInteger(limitRaw) && limitRaw > 0 && entries.length > limitRaw) {
      entries = entries.slice(0, limitRaw);
    }
    return {
      status: 200,
      body: {
        entries,
        total,
        retention_days: 90,
        max_entries: 500,
        scanned_at: '2026-10-31T21:46:00Z',
      },
    };
  }

  function modsTreeRoute(reqUrl: string): Reply {
    const modId = new URL(reqUrl, 'http://127.0.0.1').searchParams.get('mod_id')?.trim() ?? '';
    if (!modId) return fail(400, 'missing_mod_id', 'mod_id required');
    const mods = ensureMods();
    const byId = new Map(mods.map((m) => [m.id, m]));
    const target = byId.get(modId);
    if (!target) return fail(404, 'mod_not_found', 'Mod not found in Scanning / report data');

    const nodeFor = (id: string, mandatory: boolean, type?: string) => {
      const m = byId.get(id);
      return {
        mod_id: id,
        mandatory,
        ...(type ? { type } : {}),
        ...(m?.display_name ? { display_name: m.display_name } : {}),
        ...(m?.version ? { version: m.version } : {}),
        ...(m?.side_score ? { side_score: m.side_score } : {}),
      };
    };

    const buildDeps = (id: string, depth: number, seen: Set<string>): unknown[] => {
      if (depth >= 6) return [];
      const m = byId.get(id);
      const deps = m?.dependencies ?? [];
      return deps
        .filter((d) => !seen.has(d.modId))
        .map((d) => {
          const next = new Set(seen);
          next.add(d.modId);
          return { ...nodeFor(d.modId, Boolean(d.mandatory), d.type), children: buildDeps(d.modId, depth + 1, next) };
        });
    };

    const buildDependents = (id: string, depth: number, seen: Set<string>): unknown[] => {
      if (depth >= 6) return [];
      const users = mods.filter(
        (m) =>
          (m.dependencies ?? []).some((d) => {
            const t = (d.type ?? '').toLowerCase();
            return d.modId === id && t !== 'incompatible' && t !== 'discouraged';
          }) && !seen.has(m.id),
      );
      return users.map((u) => {
        const next = new Set(seen);
        next.add(u.id);
        return { ...nodeFor(u.id, true), children: buildDependents(u.id, depth + 1, next) };
      });
    };

    const visited = new Set([modId]);
    const dependentsRoot = {
      ...nodeFor(modId, true),
      children:
        modId === 'create'
          ? MOCK_CREATE_DEPENDENTS.map((d) => ({ ...nodeFor(d.mod_id, d.mandatory), children: [] }))
          : buildDependents(modId, 0, new Set(visited)),
    };
    return {
      status: 200,
      body: {
        mod_id: modId,
        source: 'facts',
        ...(target.side_score ? { side_score: target.side_score } : {}),
        // Java (ModDependencyGraph.toTree) sends each direction as one root node with children.
        dependents: dependentsRoot,
        dependencies: { ...nodeFor(modId, true), children: buildDeps(modId, 0, new Set(visited)) },
      },
    };
  }

  function findPackageRoute(body: Body): Reply {
    const denied = writer();
    if (denied) return denied;
    const pkg = typeof body.package === 'string' ? body.package.trim() : '';
    if (!pkg) return fail(400, 'package required');
    const matches = MOCK_FORENSICS_CLASS_CATALOG.filter(
      (c) => pkg.startsWith(c.prefix) || c.prefix.startsWith(pkg),
    ).map((c) => ({
      // Java (ForensicsFindService.lookupPackage) sends mod_id, jar, match_count 1 and package_path when known.
      mod_id: c.mod_id,
      jar: c.jar,
      match_count: 1,
      package_path: c.nested_path ? `${c.jar}!/${c.nested_path}` : c.prefix.replace(/\./g, '/'),
    }));
    return {
      status: 200,
      body: {
        package: pkg,
        mode: typeof body.mode === 'string' && body.mode ? body.mode : 'prefix',
        matches,
        index_built_at: '2026-10-31T21:30:00Z',
        truncated: false,
        refreshing: false,
      },
    };
  }

  function scanCorruptRoute(): Reply {
    const denied = writer();
    if (denied) return denied;
    return { status: 200, body: { corrupt_count: 0, corrupt: [], refreshing: false } };
  }

  function configsGetRoute(reqUrl: string, p: Params): Reply {
    const denied = capGate('mods.config', 'This account cannot edit mod configs.');
    if (denied) return denied;
    if (p.configsOff) return fail(403, 'mod_config_edit_disabled', 'Config editing is disabled (MOD_CONFIG_EDIT_ENABLED=false)');
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const reqPath = q.get('path')?.trim() ?? '';
    if (!reqPath) {
      const files = [...configFiles.values()].map((f) => ({
        path: f.path,
        size: Buffer.byteLength(f.content, 'utf8'),
        mtime: f.mtime,
        has_backup: configBackups.has(f.path),
        secret_hint: f.secret_hint,
        ...(MOCK_CONFIG_OWNERS[f.path] ? { owner_mod_id: MOCK_CONFIG_OWNERS[f.path] } : {}),
      }));
      return { status: 200, body: { files } };
    }
    if (reqPath.includes('..') || !reqPath.startsWith('config/')) return fail(400, 'bad_path', 'invalid path');
    const entry = configFiles.get(reqPath);
    if (!entry) return fail(404, 'not_found', 'config not found');
    return {
      status: 200,
      body: {
        path: entry.path,
        content: entry.content,
        mtime: entry.mtime,
        size: Buffer.byteLength(entry.content, 'utf8'),
        secret_hint: entry.secret_hint,
        editor: entry.editor,
        ...(entry.fields ? { fields: entry.fields } : {}),
        parse_warnings: entry.parse_warnings,
      },
    };
  }

  function configsPutRoute(body: Body, p: Params): Reply {
    const denied = capGate('mods.config', 'This account cannot edit mod configs.');
    if (denied) return denied;
    if (p.configsOff) return fail(403, 'mod_config_edit_disabled', 'Config editing is disabled (MOD_CONFIG_EDIT_ENABLED=false)');
    const reqPath = typeof body.path === 'string' ? body.path.trim() : '';
    if (!reqPath || reqPath.includes('..') || !reqPath.startsWith('config/')) return fail(400, 'bad_path', 'invalid path');
    const entry = configFiles.get(reqPath);
    if (!entry) return fail(404, 'not_found', 'config not found');
    const expectedMtime = Number(body.expected_mtime);
    if (!Number.isFinite(expectedMtime)) return fail(400, 'expected_mtime required');
    if (expectedMtime !== entry.mtime) return fail(409, 'mtime_conflict', 'file changed on disk');

    let nextContent = '';
    if (Array.isArray(body.fields)) {
      nextContent = applyMockTomlFields(entry.content, body.fields as MockConfigField[]);
    } else if (typeof body.content === 'string') {
      nextContent = body.content;
    } else {
      return fail(400, 'content or fields required');
    }
    const nextSize = Buffer.byteLength(nextContent, 'utf8');
    if (nextSize > 512 * 1024) return fail(413, 'oversize', 'file too large');

    configBackups.set(reqPath, entry.content);
    const parsed = parseSimpleTomlForm(nextContent);
    entry.content = nextContent;
    entry.mtime += 1;
    entry.secret_hint = /(password|token|secret|api[_-]?key)\s*[=:]/i.test(nextContent);
    entry.editor = parsed.editor;
    entry.fields = parsed.fields;
    entry.parse_warnings = parsed.parse_warnings;
    return {
      status: 200,
      body: { path: entry.path, mtime: entry.mtime, size: nextSize, backup_path: `watchtower/config-backups/${entry.path}.bak` },
    };
  }

  function configsUndoRoute(body: Body, p: Params): Reply {
    const denied = capGate('mods.config', 'This account cannot edit mod configs.');
    if (denied) return denied;
    if (p.configsOff) return fail(403, 'mod_config_edit_disabled', 'Config editing is disabled (MOD_CONFIG_EDIT_ENABLED=false)');
    const reqPath = typeof body.path === 'string' ? body.path.trim() : '';
    if (!reqPath || reqPath.includes('..') || !reqPath.startsWith('config/')) return fail(400, 'bad_path', 'invalid path');
    const entry = configFiles.get(reqPath);
    if (!entry) return fail(404, 'not_found', 'config not found');
    const prev = configBackups.get(reqPath);
    if (prev === undefined) return fail(404, 'no_backup', 'no backup to undo');
    configBackups.delete(reqPath);
    const parsed = parseSimpleTomlForm(prev);
    entry.content = prev;
    entry.mtime += 1;
    entry.editor = parsed.editor;
    entry.fields = parsed.fields;
    entry.parse_warnings = parsed.parse_warnings;
    return {
      status: 200,
      body: { path: entry.path, mtime: entry.mtime, size: Buffer.byteLength(prev, 'utf8'), restored_from: `${entry.path}.bak` },
    };
  }

  function mutateStatusRoute(): Reply {
    const active = activeMutateJobId ? mutateJobs.get(activeMutateJobId)?.job : undefined;
    return {
      status: 200,
      body: {
        busy: Boolean(active),
        ...(active ? {
          job_id: active.id,
          kind: active.kind,
          state: active.state,
          actor: active.actor_name,
          actor_id: active.actor_id,
          mod_id: active.mod_id,
        } : {}),
        needs_restart: restartJars.length > 0,
        needs_restart_detail: { active: restartJars.length > 0, jars: [...restartJars] },
        live_server: true,
      },
    };
  }

  function mutateVersionsRoute(reqUrl: string): Reply {
    const q = new URL(reqUrl, 'http://127.0.0.1').searchParams;
    const modId = q.get('mod_id')?.trim() ?? '';
    const projectId = q.get('project_id')?.trim() ?? '';
    let entry = modId ? MOCK_MOD_VERSIONS[modId] : undefined;
    if (!entry && projectId) {
      entry = Object.values(MOCK_MOD_VERSIONS).find((v) => v.project_id === projectId);
    }
    const full = (modId ? MOCK_ALL_VERSIONS[modId] : undefined) ?? Object.values(MOCK_ALL_VERSIONS).find((v) => v.project_id === projectId);
    if (full && q.get('all') === '1') {
      return { status: 200, body: { project_id: full.project_id, ...(modId ? { mod_id: modId } : {}), versions: full.versions, truncated: false } };
    }
    if (full) {
      return { status: 200, body: { project_id: full.project_id, ...(modId ? { mod_id: modId } : {}), versions: thisGameVersionOnly(full.versions) } };
    }
    if (!entry) {
      const mod = ensureMods().find((m) => m.id === modId);
      if (!mod?.modrinth_project_id && !projectId) {
        return fail(400, 'missing_project', 'Provide project_id or a mod_id with a known Modrinth project');
      }
      return { status: 200, body: { project_id: projectId || mod?.modrinth_project_id || '', ...(modId ? { mod_id: modId } : {}), versions: [] } };
    }
    return {
      status: 200,
      body: { project_id: entry.project_id, ...(modId ? { mod_id: modId } : {}), versions: entry.versions },
    };
  }

  function mutateBackupsRoute(reqUrl: string): Reply {
    const modId = new URL(reqUrl, 'http://127.0.0.1').searchParams.get('mod_id')?.trim() ?? '';
    const all = ensureBackups();
    return {
      status: 200,
      body: { backups: modId ? all.filter((b) => b.mod_id === modId) : all },
    };
  }

  const JOB_STATES: MockMutateJob['state'][] = ['queued', 'fetching', 'verifying', 'checking', 'backing_up', 'applying', 'done'];

  function evaluateMockRequirements(job: MockMutateJob): {
    problems: NonNullable<MockMutateJob['requirements_problems']>;
    suggestions: NonNullable<MockMutateJob['suggested_additions']>;
  } | null {
    if (job.kind !== 'swap' && job.kind !== 'batch_swap') return null;
    const mods = ensureMods();
    const moonlight = mods.find((m) => m.id === 'moonlight');
    if (!moonlight || moonlight.version !== '2.13.4') return null;
    const targets = job.kind === 'batch_swap' ? job.steps.map((s) => s.mod_id) : [job.mod_id ?? ''];
    if (targets.includes('moonlight')) return null;

    const problems: NonNullable<MockMutateJob['requirements_problems']> = [];
    const neededBy: string[] = [];
    if (targets.includes('supplementaries')) {
      neededBy.push('Supplementaries');
      problems.push({
        kind: 'version_out_of_range',
        source_mod_id: 'supplementaries',
        source_name: 'Supplementaries',
        source_version: '3.1.13',
        target_mod_id: 'moonlight',
        target_name: 'Moonlight Lib',
        required_range: '[2.13.9,)',
        installed_version: '2.13.4',
        message: 'Supplementaries 3.1.13 needs Moonlight Lib 2.13.9 or newer. You have 2.13.4.',
      });
    }
    if (targets.includes('amendments')) {
      neededBy.push('Amendments');
      problems.push({
        kind: 'version_out_of_range',
        source_mod_id: 'amendments',
        source_name: 'Amendments',
        source_version: '1.21-2.1.3',
        target_mod_id: 'moonlight',
        target_name: 'Moonlight Lib',
        required_range: '[2.13.7,)',
        installed_version: '2.13.4',
        message: 'Amendments 1.21-2.1.3 needs Moonlight Lib 2.13.7 or newer. You have 2.13.4.',
      });
    }
    if (problems.length === 0) return null;
    return {
      problems,
      suggestions: [
        {
          mod_id: 'moonlight',
          display_name: 'Moonlight Lib',
          jar_basename: moonlight.jar_file ?? 'moonlight-1.21-2.13.4-neoforge.jar',
          current_version: '2.13.4',
          project_id: moonlight.modrinth_project_id ?? 'twkfQtEc',
          version_id: 'moonlight-2.13.9',
          version_number: '2.13.9',
          impact_fingerprint: 'ifp_moonlight_2139',
          needed_by: neededBy,
        },
      ],
    };
  }

  function applyMutateJobEffect(job: MockMutateJob): void {
    const mods = ensureMods();
    const backups = ensureBackups();
    const now = '2026-10-31T21:46:00Z';
    if (job.kind === 'swap' || job.kind === 'batch_swap') {
      const targets = job.kind === 'batch_swap'
        ? job.steps.map((s) => ({ mod_id: s.mod_id, version_id: s.version_id }))
        : [{ mod_id: job.mod_id ?? '', version_id: job.version_id ?? '' }];
      for (const t of targets) {
        const mod = mods.find((m) => m.id === t.mod_id);
        const ver = MOCK_MOD_VERSIONS[t.mod_id]?.versions.find((v) => v.id === t.version_id);
        const prevVer = mod?.version ?? 'unknown';
        const prevJar = mod?.jar_file ?? `${t.mod_id}.jar`;
        const nextJar = ver?.files[0]?.filename ?? prevJar;
        const nextVer = ver?.version_number ?? t.version_id;
        const backupId = `bak_${++mutateSeq}`;
        // Like the server, each batch step names its own backup so the result screen can undo it.
        const step = job.steps.find((s) => s.mod_id === t.mod_id);
        if (step) step.backup_id = backupId;
        else job.backup_id = backupId;
        backups.unshift({
          backup_id: backupId,
          mod_id: t.mod_id,
          jar_basename: prevJar,
          swapped_in_basename: nextJar,
          created_at: now,
          relative_dir: `${t.mod_id}/${now}__${prevVer}__${nextVer}`,
          from_version: prevVer,
          to_version: nextVer,
          sha512: ver?.files[0]?.hashes.sha512 ?? '0'.repeat(128),
          job_id: job.id,
          actor_id: job.actor_id,
          actor_name: job.actor_name,
          kind: 'swap',
        });
        if (mod) {
          mod.version = nextVer;
          mod.jar_file = nextJar;
          mod.modrinth_outdated = false;
          modsStateDirty = true;
        }
        recordRestartJar(nextJar);
      }
      for (const s of job.steps) s.state = 'done';
    } else if (job.kind === 'quarantine' && job.mod_id) {
      const mod = mods.find((m) => m.id === job.mod_id || m.jar_file === job.jar_basename);
      const jar = mod?.jar_file ?? job.jar_basename ?? `${job.mod_id}.jar`;
      backups.unshift({
        backup_id: `bak_${++mutateSeq}`,
        mod_id: mod?.id ?? job.mod_id,
        jar_basename: jar,
        created_at: now,
        relative_dir: `${job.mod_id}/${now}__quarantine`,
        from_version: mod?.version ?? 'unknown',
        to_version: 'quarantined',
        sha512: 'q'.repeat(128),
        job_id: job.id,
        actor_id: job.actor_id,
        actor_name: job.actor_name,
        kind: 'quarantine',
      });
      if (mod) {
        mod.disabled = true;
        modsStateDirty = true;
      }
      recordRestartJar(jar);
    } else if (job.kind === 'undo') {
      const idx = backups.findIndex((b) => (job.backup_id ? b.backup_id === job.backup_id : b.mod_id === job.mod_id));
      if (idx >= 0) {
        const bak = backups[idx]!;
        const mod = mods.find((m) => m.id === bak.mod_id);
        if (mod) {
          mod.disabled = false;
          mod.jar_file = bak.jar_basename;
          if (bak.kind !== 'quarantine') mod.version = bak.from_version;
          modsStateDirty = true;
        }
        backups.splice(idx, 1);
        recordRestartJar(bak.jar_basename);
      }
    }
  }

  function startMutateJob(job: MockMutateJob): Reply {
    mutateJobs.set(job.id, { job, pollStep: 0, applied: false });
    activeMutateJobId = job.id;
    return { status: 202, body: { ok: true, job_id: job.id, state: job.state, job } };
  }

  function mutateJobGetRoute(pathname: string): Reply {
    const rawId = pathname.slice('/api/mods/mutate/jobs'.length).replace(/^\/+/, '');
    const jobId = decodeURIComponent(rawId.split('/')[0] ?? '').trim();
    if (!jobId) return fail(400, 'missing_job_id', 'Job id required');
    const rec = mutateJobs.get(jobId);
    if (!rec) return fail(404, 'not_found', 'No mutate job with that id');
    if (rec.pollStep < JOB_STATES.length - 1) {
      rec.pollStep += 1;
      rec.job.state = JOB_STATES[rec.pollStep]!;
      rec.job.updated_at = '2026-10-31T21:46:00Z';
      if (rec.job.state === 'checking') {
        const reqFail = evaluateMockRequirements(rec.job);
        if (reqFail) {
          rec.job.state = 'failed';
          rec.job.error_code = 'requirements_unmet';
          rec.job.error = reqFail.problems[0]?.message ?? 'Unmet mod requirements.';
          rec.job.requirements_problems = reqFail.problems;
          rec.job.suggested_additions = reqFail.suggestions;
          rec.applied = true;
          if (activeMutateJobId === jobId) activeMutateJobId = null;
          return { status: 200, body: rec.job };
        }
      }
    }
    if (rec.job.state === 'done' && !rec.applied) {
      rec.applied = true;
      applyMutateJobEffect(rec.job);
      if (activeMutateJobId === jobId) activeMutateJobId = null;
    }
    return { status: 200, body: rec.job };
  }

  function mutatePrecheck(cap: string, deniedMessage: string, body: Body, p: Params): Reply | null {
    const denied = capGate(cap, deniedMessage);
    if (denied) return denied;
    if (p.mutateOff) return fail(403, 'feature_disabled', 'Assisted mod jar changes are disabled (MOD_MUTATE_ENABLED=false)');
    if (activeMutateJobId) return fail(409, 'mutate_busy', 'Another mod change is already running');
    if (body.confirm !== true) return fail(400, 'confirm_required', 'confirm: true is required');
    return null;
  }

  function mutateSwapRoute(body: Body, p: Params): Reply {
    const blocked = mutatePrecheck('mods.mutate', 'This account cannot update or swap mods.', body, p);
    if (blocked) return blocked;
    const modId = typeof body.mod_id === 'string' ? body.mod_id.trim() : '';
    const versionId = typeof body.modrinth_version_id === 'string'
      ? body.modrinth_version_id.trim()
      : typeof body.version_id === 'string'
        ? body.version_id.trim()
        : '';
    if (!modId || !versionId) return fail(400, 'invalid_request', 'mod_id and modrinth_version_id are required');
    const fp = typeof body.impact_fingerprint === 'string' ? body.impact_fingerprint.trim() : '';
    if (!fp) return fail(400, 'impact_fingerprint_required', 'Refresh updates before applying this swap.');
    const ver = MOCK_MOD_VERSIONS[modId]?.versions.find((v) => v.id === versionId);
    if (ver && ver.impact_fingerprint !== fp) {
      return fail(409, 'impact_fingerprint_mismatch', 'Pack impact changed since you opened this update.');
    }
    const id = `mut_${++mutateSeq}`;
    return startMutateJob({
      id,
      kind: 'swap',
      state: 'queued',
      created_at: '2026-10-31T21:46:00Z',
      updated_at: '2026-10-31T21:46:00Z',
      actor_id: `acct_${user!.name}`,
      actor_name: user!.name,
      mod_id: modId,
      version_id: versionId,
      impact_fingerprint: fp,
      steps: [],
    });
  }

  function mutateBatchRoute(body: Body, p: Params): Reply {
    const blocked = mutatePrecheck('mods.mutate', 'This account cannot update or swap mods.', body, p);
    if (blocked) return blocked;
    const steps = Array.isArray(body.steps) ? (body.steps as Array<{ mod_id?: string; version_id?: string; modrinth_version_id?: string }>) : [];
    if (steps.length === 0) return fail(400, 'invalid_request', 'steps array is required');
    const perStep = Array.isArray(body.impact_fingerprints)
      ? (body.impact_fingerprints as Array<{ mod_id?: string; version_id?: string; fingerprint?: string }>)
      : null;
    const singleFp = typeof body.impact_fingerprint === 'string' ? body.impact_fingerprint.trim() : '';
    if (!perStep && !singleFp) return fail(400, 'impact_fingerprint_required', 'Impact fingerprint is required.');

    const rep = load('reports-latest.json') as {
      facts?: { optional?: { modrinth_updates?: Array<{ mod_id: string; impact_verdict?: string; impact_fingerprint?: string }> } };
    };
    const updateMap = new Map((rep.facts?.optional?.modrinth_updates ?? []).map((u) => [u.mod_id, u]));
    const needsNonSafe = steps.some((s) => (updateMap.get(String(s.mod_id ?? ''))?.impact_verdict ?? 'unknown') !== 'safe');
    if (needsNonSafe && body.allow_non_safe !== true) {
      return fail(400, 'non_safe_confirm_required', 'Some selected updates are not marked Safe.');
    }
    if (perStep) {
      for (const s of steps) {
        const mId = String(s.mod_id ?? '');
        const vId = String(s.version_id ?? s.modrinth_version_id ?? '');
        const hit = perStep.find((x) => x.mod_id === mId && x.version_id === vId);
        if (!hit?.fingerprint) return fail(400, 'impact_fingerprint_required', 'Impact fingerprint missing for step.');
        const ver = MOCK_MOD_VERSIONS[mId]?.versions.find((v) => v.id === vId);
        if (ver && ver.impact_fingerprint !== hit.fingerprint) {
          return fail(409, 'impact_fingerprint_mismatch', 'Pack impact changed since you opened updates.');
        }
      }
    }
    const id = `mut_${++mutateSeq}`;
    return startMutateJob({
      id,
      kind: 'batch_swap',
      state: 'queued',
      created_at: '2026-10-31T21:46:00Z',
      updated_at: '2026-10-31T21:46:00Z',
      actor_id: `acct_${user!.name}`,
      actor_name: user!.name,
      continue_on_failure: body.continue_on_failure === true,
      steps: steps.map((s) => ({
        mod_id: String(s.mod_id ?? ''),
        version_id: String(s.version_id ?? s.modrinth_version_id ?? ''),
        state: 'queued',
      })),
    });
  }

  function mutateQuarantineRoute(body: Body, p: Params): Reply {
    const blocked = mutatePrecheck('mods.disable', 'This account cannot quarantine mods.', body, p);
    if (blocked) return blocked;
    const modId = typeof body.mod_id === 'string' ? body.mod_id.trim() : '';
    const jar = typeof body.jar === 'string' ? body.jar.trim() : typeof body.jar_basename === 'string' ? body.jar_basename.trim() : '';
    if (!modId && !jar) return fail(400, 'invalid_request', 'mod_id or jar is required');
    const mod = ensureMods().find((m) => (modId && m.id === modId) || (jar && m.jar_file === jar));
    const risk = mod?.world_risk ?? { high: mod?.id === 'create' || modId === 'create', level: mod?.id === 'create' || modId === 'create' ? 'high' : 'none', reasons: ['world_dimension_folders:create'] };
    if ((risk.high || risk.level === 'high') && body.confirm_world_risk !== true) {
      return {
        status: 400,
        body: {
          error: 'world_risk_confirm_required',
          error_code: 'world_risk_confirm_required',
          message: 'This mod may break the world if removed. Review world risk before confirming.',
          world_risk: risk,
        },
      };
    }
    const id = `mut_${++mutateSeq}`;
    return startMutateJob({
      id,
      kind: 'quarantine',
      state: 'queued',
      created_at: '2026-10-31T21:46:00Z',
      updated_at: '2026-10-31T21:46:00Z',
      actor_id: `acct_${user!.name}`,
      actor_name: user!.name,
      mod_id: mod?.id ?? modId,
      jar_basename: jar || mod?.jar_file,
      steps: [],
    });
  }

  function mutateUndoRoute(body: Body, p: Params): Reply {
    const blocked = mutatePrecheck('mods.mutate', 'This account cannot undo mod changes.', body, p);
    if (blocked) return blocked;
    const backupId = typeof body.backup_id === 'string' ? body.backup_id.trim() : '';
    const modId = typeof body.mod_id === 'string' ? body.mod_id.trim() : '';
    if (!backupId && !modId) return fail(400, 'invalid_request', 'Provide backup_id or mod_id');
    const target = ensureBackups().find((b) => (backupId ? b.backup_id === backupId : b.mod_id === modId));
    if (!target) return fail(404, 'not_found', 'Backup not found');
    if (target.kind === 'quarantine') {
      const disDenied = capGate('mods.disable', 'Undoing a quarantine backup requires mods.disable.');
      if (disDenied) return disDenied;
    }
    const id = `mut_${++mutateSeq}`;
    return startMutateJob({
      id,
      kind: 'undo',
      state: 'queued',
      created_at: '2026-10-31T21:46:00Z',
      updated_at: '2026-10-31T21:46:00Z',
      actor_id: `acct_${user!.name}`,
      actor_name: user!.name,
      mod_id: target.mod_id,
      backup_id: target.backup_id,
      steps: [],
    });
  }

  function modsUpdatesPlanRoute(body: Body): Reply {
    const rawSelected = Array.isArray(body?.selected) ? body.selected : [];
    const selectedIds = rawSelected
      .map((s) => (typeof s === 'string' ? s : String((s as Record<string, unknown>)?.mod_id ?? '')))
      .filter(Boolean);
    const ops = load('ops-cache.json') as {
      modrinth_scan?: {
        updates?: Array<Record<string, unknown>>;
        update_plan?: {
          groups?: Array<{
            id: string;
            status: 'ready' | 'blocked';
            reason?: string;
            problems?: string[];
            steps: Array<Record<string, unknown>>;
          }>;
          mod_to_group?: Record<string, string>;
        };
      };
    };
    const scan = ops.modrinth_scan ?? {};
    const plan = scan.update_plan;
    const updatesByMod = new Map<string, Record<string, unknown>>();
    for (const u of scan.updates ?? []) {
      const id = String(u.mod_id ?? u.id ?? '').toLowerCase();
      if (id) updatesByMod.set(id, u);
    }

    const steps: Array<Record<string, unknown>> = [];
    const seen = new Set<string>();
    const selectedLower = new Set(selectedIds.map((x) => x.toLowerCase()));
    let blockedReason: string | undefined;
    const problems: string[] = [];

    for (const rawId of selectedIds) {
      const key = rawId.toLowerCase();
      const gid = plan?.mod_to_group?.[key];
      const grp = gid ? plan?.groups?.find((g) => g.id === gid) : undefined;
      if (grp && grp.status === 'blocked') {
        blockedReason = blockedReason ?? grp.reason;
        for (const p of grp.problems ?? []) problems.push(p);
        continue;
      }
      if (grp && grp.steps.length > 0) {
        for (const st of grp.steps) {
          const skey = String(st.mod_id ?? '').toLowerCase();
          if (!skey || seen.has(skey)) continue;
          seen.add(skey);
          const u = updatesByMod.get(skey);
          steps.push({
            ...st,
            added_automatically: !selectedLower.has(skey),
            impact_fingerprint: String(st.impact_fingerprint ?? u?.impact_fingerprint ?? `ifp_${skey}`),
          });
        }
        continue;
      }
      if (!seen.has(key)) {
        seen.add(key);
        const u = updatesByMod.get(key);
        if (u) {
          steps.push({
            mod_id: String(u.mod_id ?? rawId),
            display_name: String(u.title ?? u.display_name ?? rawId),
            from_version: String(u.current_version ?? ''),
            to_version: String(u.latest_compatible ?? ''),
            version_id: String(u.compatible_version_id ?? `${key}-${u.latest_compatible ?? '1.0'}`),
            added_automatically: false,
            needed_by: [],
            why: 'You selected this update.',
            impact_fingerprint: String(u.impact_fingerprint ?? `ifp_${key}`),
          });
        }
      }
    }

    return {
      status: 200,
      body: {
        ok: !blockedReason,
        status: blockedReason ? 'blocked' : 'ready',
        ...(blockedReason ? { reason: blockedReason } : {}),
        problems,
        steps,
      },
    };
  }

  const posts: Record<string, (body: Body, reqUrl: string, p: Params) => Reply> = {
    '/api/issues/ack': ackRoute,
    '/api/issues/acknowledge-all': ackAllRoute,
    '/api/issues/suppress': suppressRoute,
    '/api/crashes/ack': crashAckRoute,
    '/api/crashes/acknowledge-all': crashAckAllRoute,
    '/api/crashes/scan': crashScanRoute,
    '/api/modrinth/scan': (_body, _reqUrl, p) => modrinthScanRoute(p),
    '/api/modrinth/cache/clear': (_body, _reqUrl, p) => modrinthCacheClearRoute(p),
    '/api/mods/scan': () => modsScanRoute(),
    '/api/mods/disable': (body) => disableEnableRoute(body, true),
    '/api/mods/enable': (body) => disableEnableRoute(body, false),
    '/api/mods/updates/plan': (body) => modsUpdatesPlanRoute(body),
    '/api/mods/configs/undo': (body, _reqUrl, p) => configsUndoRoute(body, p),
    '/api/mods/mutate/swap': (body, _reqUrl, p) => mutateSwapRoute(body, p),
    '/api/mods/mutate/batch': (body, _reqUrl, p) => mutateBatchRoute(body, p),
    '/api/mods/mutate/quarantine': (body, _reqUrl, p) => mutateQuarantineRoute(body, p),
    '/api/mods/mutate/undo': (body, _reqUrl, p) => mutateUndoRoute(body, p),
    '/api/mods/forensics/find-class': findClassRoute,
    '/api/mods/forensics/find-package': findPackageRoute,
    '/api/mods/forensics/scan-corrupt': () => scanCorruptRoute(),
    '/api/activity/scan': activityScanRoute,
    '/api/incidents/pin': incidentPinRoute,
    '/api/performance/baseline': performanceBaselineRoute,
    '/api/weekly-digest': weeklyDigestPostRoute,
    '/api/spark/import': (body, reqUrl) => sparkImportRoute(reqUrl, body),
    '/api/auth/login': login,
    '/api/auth/totp': totp,
    '/api/auth/change-password': changePassword,
    '/api/auth/logout': logout,
    '/api/storage/recovery': recoverRoute,
    '/api/storage/cancel': cancelRoute,
  };

  const send = (res: ServerResponse, r: Reply) => {
    res.statusCode = r.status;
    if (r.contentType) res.setHeader('content-type', r.contentType);
    for (const [k, v] of Object.entries(r.headers ?? {})) res.setHeader(k, v);
    res.end(typeof r.body === 'string' ? r.body : JSON.stringify(r.body));
  };

  return (req: IncomingMessage, res: ServerResponse, next: Next): void | Promise<void> => {
    const pathname = (req.url ?? '').split('?')[0];
    if (!pathname.startsWith('/api/')) return next();
    res.setHeader('content-type', 'application/json; charset=utf-8');
    const p = pageParams(req);
    seed(p);

    if (backupsScenario && req.method === 'GET' && pathname === '/api/backups/test-restore/status') {
      return send(res, { status: 200, body: JSON.stringify({ ok: true, job: backupsScenarioState(backupsScenario).job }) });
    }
    // Stage 7 (Backups, Sources, Settings, Support): scripts/mock-stage7.ts answers its own routes.
    if (stage7Handles(req.method ?? '', pathname)) {
      const go = (body: Body) => {
        const query = new URL(req.url ?? '', 'http://mock').searchParams;
        const r = handleStage7(
          { method: req.method ?? 'GET', pathname, query, body },
          { user, fullyAuthed: !!user && !(user.twoStep && !twoStepDone), accounts, state: s7, load, storageDoc, password: PASSWORD, twoStepCode: TWO_STEP_CODE },
        );
        if (r) return send(res, r);
        const fallback = posts[pathname];
        return send(res, fallback ? fallback(body, req.url ?? '', p) : { status: 404, body: { error: `no mock for ${pathname}` } });
      };
      return req.method === 'GET' ? go({}) : readBody(req).then(go);
    }
    // Stage 8 (setup wizard record and first check): scripts/mock-stage8.ts.
    if (stage8Handles(req.method ?? '', pathname)) {
      const go = (body: Body) => {
        const query = new URL(req.url ?? '', 'http://mock').searchParams;
        const r = handleStage8(
          { method: req.method ?? 'GET', pathname, query, body },
          { user, fullyAuthed: !!user && !(user.twoStep && !twoStepDone), state: s8 },
        );
        return send(res, r ?? { status: 404, body: { error: `no mock for ${pathname}` } });
      };
      return req.method === 'GET' ? go({}) : readBody(req).then(go);
    }
    if (req.method === 'GET') {
      if (pathname === '/api/auth/session') return send(res, session());
      if (pathname === '/api/live') return send(res, { status: 200, body: live() });
      if (pathname === '/api/samples') return send(res, samplesRoute(req.url ?? ''));
      if (pathname === '/api/storage') return send(res, { status: 200, body: storageDoc() });
      if (pathname === '/api/issues/acks') return send(res, { status: 200, body: ackedDoc() });
      if (pathname === '/api/ops-cache') return send(res, { status: 200, body: opsDoc() });
      if (pathname === '/api/issues/peek') return send(res, { status: 200, body: peekDoc() });
      if (pathname === '/api/overview/meta') return send(res, { status: 200, body: metaDoc() });
      if (pathname === '/api/reports/latest') {
        return send(res, opts?.serveLegacyReport ? { status: 200, body: reportsLatestDoc() } : { status: 404, body: { error: 'no_report' } });
      }
      if (pathname === '/api/soft-hang/dump') return send(res, softHangDumpRoute(req.url ?? ''));
      if (pathname === '/api/crashes') return send(res, { status: 200, body: crashesDoc() });
      if (pathname === '/api/crashes/acks') return send(res, { status: 200, body: crashAcksDoc() });
      if (pathname === '/api/crashes/context') return send(res, crashContextRoute(req.url ?? ''));
      if (pathname === '/api/crashes/report') return send(res, crashReportRoute(req.url ?? ''));
      if (pathname === '/api/crashes/page') return crashPageRoute(req.url ?? '', res);
      if (pathname === '/api/logs/index') return send(res, { status: 200, body: fs.readFileSync(path.join(dir, 'logs-list.json'), 'utf8') });
      if (pathname === '/api/logs/content') return send(res, logsContentRoute(req.url ?? ''));
      if (pathname === '/api/mods/log-lines') return send(res, modLogLinesRoute(req.url ?? ''));
      if (pathname === '/api/activity') return send(res, activityRoute(req.url ?? ''));
      if (pathname === '/api/storage/browse') {
        const reqPath = new URL(req.url ?? '', 'http://127.0.0.1').searchParams.get('path')?.replace(/^\/+|\/+$/g, '') ?? '';
        const TREE: Record<string, { entries: Array<{ name: string; kind: 'dir' | 'file'; bytes: number; files: number; has_children: boolean }> }> = {
          '': {
            entries: [
              { name: 'world', kind: 'dir', bytes: 8_400_000_000, files: 1420, has_children: true },
              { name: 'watchtower', kind: 'dir', bytes: 420_000_000, files: 88, has_children: true },
              { name: 'mods', kind: 'dir', bytes: 310_000_000, files: 146, has_children: true },
              { name: 'logs', kind: 'dir', bytes: 45_000_000, files: 18, has_children: true },
            ],
          },
          world: {
            entries: [
              { name: 'region', kind: 'dir', bytes: 5_200_000_000, files: 640, has_children: true },
              { name: 'dimensions', kind: 'dir', bytes: 2_600_000_000, files: 520, has_children: true },
              { name: 'playerdata', kind: 'dir', bytes: 120_000_000, files: 180, has_children: false },
            ],
          },
          'world/region': {
            entries: [
              { name: 'r.0.0.mca', kind: 'file', bytes: 18_500_000, files: 1, has_children: false },
              { name: 'r.-1.0.mca', kind: 'file', bytes: 14_200_000, files: 1, has_children: false },
            ],
          },
          'world/dimensions': {
            entries: [
              { name: 'twilightforest', kind: 'dir', bytes: 1_400_000_000, files: 310, has_children: true },
              { name: 'minecraft', kind: 'dir', bytes: 1_200_000_000, files: 210, has_children: true },
            ],
          },
          'world/dimensions/twilightforest': {
            entries: [
              { name: 'region', kind: 'dir', bytes: 1_400_000_000, files: 310, has_children: true },
            ],
          },
          'world/dimensions/twilightforest/region': {
            entries: [
              { name: 'r.0.0.mca', kind: 'file', bytes: 12_400_000, files: 1, has_children: false },
            ],
          },
        };
        const node = TREE[reqPath];
        if (!node) return send(res, fail(400, 'invalid_path', `Folder not found: ${reqPath}`));
        const breadcrumbs = [{ label: 'Server folder', path: '' }];
        if (reqPath) {
          let acc = '';
          for (const seg of reqPath.split('/')) {
            acc = acc ? `${acc}/${seg}` : seg;
            breadcrumbs.push({ label: seg, path: acc });
          }
        }
        const entries = node.entries.map((e) => ({ ...e, path: reqPath ? `${reqPath}/${e.name}` : e.name }));
        const total_bytes = entries.reduce((sum, e) => sum + e.bytes, 0);
        return send(res, { status: 200, body: { path: reqPath, total_bytes, truncated: false, breadcrumbs, entries } });
      }
      if (pathname === '/api/performance/dashboard') return send(res, performanceDashboardRoute(req.url ?? ''));
      if (pathname === '/api/performance/rollups') return send(res, performanceRollupsRoute(req.url ?? ''));
      if (pathname === '/api/performance/export') return performanceExportRoute(req.url ?? '', res);
      if (pathname === '/api/weekly-digest') return send(res, weeklyDigestGetRoute());
      if (pathname === '/api/spark/profiles') return send(res, sparkProfilesRoute());
      if (pathname === '/api/spark/profile') return send(res, sparkProfileRoute(req.url ?? ''));
      if (pathname === '/api/spark/tree') return send(res, sparkTreeRoute(req.url ?? ''));
      if (pathname === '/api/spark/compare') return send(res, sparkCompareRoute(req.url ?? ''));
      if (pathname === '/api/modrinth/status') return send(res, modrinthStatusRoute());
      if (pathname === '/api/mods/tree') return send(res, modsTreeRoute(req.url ?? ''));
      if (pathname === '/api/mods/history') return send(res, modsHistoryRoute(req.url ?? ''));
      if (pathname === '/api/mods/icon') {
        // Every third mod has no icon, so the letter tile shows in preview too.
        const id = new URL(req.url ?? '', 'http://x').searchParams.get('id') ?? '';
        let h = 0;
        for (const ch of id) h = (h * 31 + ch.charCodeAt(0)) >>> 0;
        if (!id || h % 3 === 0) return send(res, fail(404, 'icon_not_found'));
        const hue = h % 360;
        const letter = (id.match(/[a-z0-9]/i)?.[0] ?? '?').toUpperCase();
        const svg =
          `<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64" viewBox="0 0 64 64">` +
          `<rect width="64" height="64" fill="hsl(${hue} 30% 32%)"/>` +
          `<rect x="8" y="8" width="48" height="48" fill="hsl(${hue} 38% 46%)"/>` +
          `<text x="32" y="43" font-family="monospace" font-size="30" font-weight="700" text-anchor="middle" fill="hsl(${hue} 30% 92%)">${letter}</text></svg>`;
        return send(res, { status: 200, contentType: 'image/svg+xml', body: svg });
      }
      if (pathname === '/api/mods/forensics/status') return send(res, { status: 200, body: MOCK_FORENSICS_STATUS });
      if (pathname === '/api/mods/forensics/config-health') return send(res, { status: 200, body: MOCK_FORENSICS_CONFIG_HEALTH });
      if (pathname === '/api/mods/configs') return send(res, configsGetRoute(req.url ?? '', p));
      if (pathname === '/api/mods/modrinth-text') {
        const modId = new URL(req.url ?? '', 'http://127.0.0.1').searchParams.get('mod')?.trim() ?? '';
        const body = MOCK_MODRINTH_BODIES[modId] ?? null;
        return send(res, { status: 200, body: { mod: modId, body, url: body ? `https://modrinth.com/mod/${modId}` : null, ...(body ? {} : { why: 'not_in_scan' }) } });
      }
      if (pathname === '/api/mods/mutate/status') return send(res, mutateStatusRoute());
      if (pathname === '/api/mods/mutate/versions') return send(res, mutateVersionsRoute(req.url ?? ''));
      if (pathname === '/api/mods/mutate/backups') return send(res, mutateBackupsRoute(req.url ?? ''));
      if (pathname === '/api/mods/mutate/jobs' || pathname.startsWith('/api/mods/mutate/jobs/')) {
        return send(res, mutateJobGetRoute(pathname));
      }
      const file = path.join(dir, mockFileFor(pathname as RoutePath));
      if (fs.existsSync(file)) return send(res, { status: 200, body: fs.readFileSync(file, 'utf8') });
    }
    if (req.method === 'PUT' && pathname === '/api/mods/configs') {
      return readBody(req).then((body) => send(res, configsPutRoute(body, p)));
    }
    if (req.method === 'POST' && pathname === '/api/spark/upload') {
      return readRawBody(req).then((raw) => send(res, sparkUploadRoute(req.url ?? '', raw)));
    }
    const route = req.method === 'POST' ? posts[pathname] : undefined;
    if (route) return readBody(req).then((body) => send(res, route(body, req.url ?? '', p)));
    send(res, { status: 404, body: { error: `no mock for ${pathname}` } });
  };
}

export function mockApi(): Plugin {
  const inner = createMockHandler();
  // Backups and Sources read times from the frozen fixtures: move them to now. The handler itself stays frozen for the tests.
  const handler: ReturnType<typeof createMockHandler> = (req, res, next) => {
    const pathname = (req.url ?? '').split('?')[0];
    if (!shiftsPath(pathname)) return inner(req, res, next);
    const end = res.end.bind(res) as (chunk?: unknown, ...rest: unknown[]) => ServerResponse;
    res.end = ((chunk?: unknown, ...rest: unknown[]) => end(typeof chunk === 'string' ? shiftDoc(chunk, Date.now() - FIXTURE_NOW) : chunk, ...rest)) as typeof res.end;
    return inner(req, res, next);
  };
  return {
    name: 'watchtower-mock-api',
    configureServer(server) {
      server.middlewares.use(handler);
    },
    configurePreviewServer(server) {
      server.middlewares.use(handler);
    },
  };
}

/** Mocks run only in Vite mode "preview"; dev and preview:live never serve them. */
export function mockPlugins(mode: string): Plugin[] {
  return mode === 'preview' ? [mockApi()] : [];
}
