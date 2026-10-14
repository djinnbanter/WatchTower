import { readFileSync, existsSync, readdirSync, statSync } from 'node:fs';
import { gunzipSync } from 'node:zlib';
import { dirname, join, extname } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  bareFile,
  groupCrashes,
  mergeCrashRows,
  type CrashRow,
} from '../src/features/crashes/groups';
import {
  parseTomlForm,
  applyTomlValues,
  type TomlFormField,
} from '../src/features/mods/toml-form';
// @ts-ignore
import { loadPreviewConfigsFromDir, resolvePreviewConfigDir } from './preview-configs-dir.mjs';
// @ts-ignore
import { loadPreviewModsFromDir, readPreviewModIcon, toFixtureRunningMods } from './preview-mods-dir.mjs';
// @ts-ignore
import { applyPreviewModrinthCategoryStubs } from './preview-category-stubs.mjs';

export type FixtureResponse = { status: number; contentType: string; body: string | Buffer };
export type FixtureSession = Record<string, unknown>;

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const DATA = join(ROOT, 'data');
const TREE_DIR = join(DATA, 'spark-trees');

type DetectorCheckRow = { key: string; name: string; enabled: boolean };

const DETECTOR_CHECK_CATALOG: DetectorCheckRow[] = [
  { key: 'WORLD_PRESSURE_ENABLED', name: 'Overloaded world', enabled: true },
  { key: 'CLIENT_ON_SERVER_ISSUES_ENABLED', name: 'Client mod on the server', enabled: true },
  { key: 'JOIN_CLINIC_ENABLED', name: 'Player cannot join', enabled: true },
  { key: 'SILENT_FAIL_DETECT_ENABLED', name: 'Quiet script failure', enabled: true },
  { key: 'EXTERNAL_KILL_DETECT_ENABLED', name: 'Host killed the process', enabled: true },
  { key: 'WORLD_RISK_ENABLED', name: 'Disabled mod still tied to the world', enabled: true },
];

function defaultDetectorChecks(): DetectorCheckRow[] {
  return DETECTOR_CHECK_CATALOG.map((row) => ({ ...row }));
}

function normalizeDetectorChecks(raw: unknown): DetectorCheckRow[] {
  if (!Array.isArray(raw)) {
    return defaultDetectorChecks();
  }
  const byKey = new Map<string, DetectorCheckRow>();
  for (const item of raw) {
    if (!item || typeof item !== 'object' || Array.isArray(item)) continue;
    const row = item as Record<string, unknown>;
    const key = typeof row.key === 'string' ? row.key : '';
    if (!DETECTOR_CHECK_CATALOG.some((c) => c.key === key)) continue;
    const catalog = DETECTOR_CHECK_CATALOG.find((c) => c.key === key)!;
    byKey.set(key, {
      key,
      name: typeof row.name === 'string' && row.name.length > 0 ? row.name : catalog.name,
      enabled: typeof row.enabled === 'boolean' ? row.enabled : true,
    });
  }
  return DETECTOR_CHECK_CATALOG.map((catalog) => byKey.get(catalog.key) ?? { ...catalog });
}

function applyDetectorCheckUpdates(
  rows: DetectorCheckRow[],
  updates: Record<string, unknown>,
): DetectorCheckRow[] {
  const known = new Set(DETECTOR_CHECK_CATALOG.map((c) => c.key));
  const byKey = new Map(rows.map((row) => [row.key, { ...row }]));
  for (const [key, value] of Object.entries(updates)) {
    if (!known.has(key) || typeof value !== 'boolean') continue;
    const existing = byKey.get(key) ?? DETECTOR_CHECK_CATALOG.find((c) => c.key === key)!;
    byKey.set(key, { ...existing, enabled: value });
  }
  return DETECTOR_CHECK_CATALOG.map((catalog) => byKey.get(catalog.key) ?? { ...catalog });
}

function settingsGetPayload(session: FixtureSession): Record<string, unknown> {
  const base = (session.settings as Record<string, unknown>)
    ?? (readJson('preview-settings.json') as Record<string, unknown>)
    ?? {};
  const out = { ...base };
  if (!Array.isArray(out.checks)) {
    out.checks = defaultDetectorChecks();
  } else {
    out.checks = normalizeDetectorChecks(out.checks);
  }
  return out;
}

/** Lazily loaded full call trees for preview (mirrors live /api/spark/tree). */
const fullTreeCache = new Map<string, Record<string, unknown>>();

/** Parsed live-samples.json — avoid re-reading/parsing ~7 MB on every poll. */
let liveSamplesCache: Record<string, unknown> | null | undefined;

function readLiveSamples(): Record<string, unknown> | null {
  if (liveSamplesCache !== undefined) return liveSamplesCache;
  const raw = readJson('live-samples.json');
  liveSamplesCache =
    raw && typeof raw === 'object' && !Array.isArray(raw) ? (raw as Record<string, unknown>) : null;
  return liveSamplesCache;
}

type SamplePoint = { t?: string; v?: unknown; [k: string]: unknown };

/** Slice each series to the last `minutes` window, then evenly downsample to `maxPoints`. */
function sliceSamplesPayload(
  payload: Record<string, unknown>,
  minutes: number,
  maxPoints: number,
): Record<string, unknown> {
  const out: Record<string, unknown> = {};

  // Anchor to the latest timestamp in the fixture so static mock data never ages out
  let latestTs = 0;
  for (const value of Object.values(payload)) {
    if (Array.isArray(value) && value.length > 0) {
      const last = value[value.length - 1];
      const t = typeof last?.t === 'string' ? Date.parse(last.t) : NaN;
      if (Number.isFinite(t) && t > latestTs) latestTs = t;
    }
  }
  const refMs = latestTs > 0 ? latestTs : Date.now();
  const cutoffMs = Number.isFinite(minutes) && minutes > 0 ? refMs - minutes * 60_000 : 0;
  const cap = Number.isFinite(maxPoints) && maxPoints > 0 ? Math.floor(maxPoints) : 0;

  for (const [key, value] of Object.entries(payload)) {
    if (!Array.isArray(value)) {
      out[key] = value;
      continue;
    }
    let points = value as SamplePoint[];
    if (cutoffMs > 0) {
      points = points.filter((p) => {
        const t = typeof p?.t === 'string' ? Date.parse(p.t) : NaN;
        return Number.isFinite(t) ? t >= cutoffMs : true;
      });
    }
    if (cap > 0 && points.length > cap) {
      if (cap === 1) {
        points = [points[points.length - 1]!];
      } else {
        const step = (points.length - 1) / (cap - 1);
        const picked: SamplePoint[] = [];
        for (let i = 0; i < cap; i++) {
          picked.push(points[Math.round(i * step)]!);
        }
        // Always keep the newest tip exactly.
        picked[picked.length - 1] = points[points.length - 1]!;
        points = picked;
      }
    }
    out[key] = points;
  }
  return out;
}

function readJson(name: string): unknown {
  const path = join(DATA, name);
  if (!existsSync(path)) return null;
  return JSON.parse(readFileSync(path, 'utf8'));
}

function asRecord(v: unknown): Record<string, unknown> {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : {};
}

function asArray<T = unknown>(v: unknown): T[] {
  return Array.isArray(v) ? (v as T[]) : [];
}

function jarBaseName(jar: string): string {
  return jar.replaceAll('\\', '/').split('/').pop() || jar;
}

function jarMatchKey(jar: string): string {
  return jarBaseName(jar)
    .replace(/\.jar\.disabled$/i, '')
    .replace(/\.disabled$/i, '')
    .replace(/\.jar$/i, '')
    .toLowerCase();
}

function toDisabledJar(jar: string): string {
  const base = jarBaseName(jar);
  if (base.endsWith('.jar.disabled') || base.endsWith('.disabled')) return base;
  return base.endsWith('.jar') ? `${base}.disabled` : `${base}.disabled`;
}

function toEnabledJar(jar: string): string {
  const base = jarBaseName(jar);
  if (base.endsWith('.jar.disabled')) return base.slice(0, -'.disabled'.length);
  if (base.endsWith('.disabled')) return base.slice(0, -'.disabled'.length);
  return base;
}


type ModConfigEntry = { content: string; mtime: number; backups?: string[] };

function secretHintText(text: string): boolean {
  return /(password|token|secret|api[_-]?key)\s*[=:]/i.test(text);
}

/** Cached PREVIEW_CONFIG_DIR store — avoid re-walking hundreds of files every request. */
let previewConfigCache: { dir: string; files: Record<string, ModConfigEntry> } | null = null;

function previewConfigFilesFromEnv(): Record<string, ModConfigEntry> | null {
  const dir = resolvePreviewConfigDir();
  if (!dir) return null;
  if (previewConfigCache && previewConfigCache.dir === dir) return previewConfigCache.files;
  const files = loadPreviewConfigsFromDir(dir) as Record<string, ModConfigEntry>;
  previewConfigCache = { dir, files };
  return files;
}

function loadModConfigStore(session: FixtureSession): Record<string, ModConfigEntry> {
  const existing =
    session.modConfigs && typeof session.modConfigs === 'object'
      ? ({ ...(session.modConfigs as Record<string, ModConfigEntry>) } as Record<string, ModConfigEntry>)
      : {};

  const fromPreview = previewConfigFilesFromEnv();
  const files = fromPreview
    ? fromPreview
    : (asRecord(asRecord(readJson('mod-configs.json')).files) as Record<string, unknown>);

  // Keep in-session edits/backups, but pick up newly added files from disk/fixtures.
  for (const [pathKey, raw] of Object.entries(files)) {
    if (existing[pathKey]) continue;
    if (fromPreview) {
      const row = raw as ModConfigEntry;
      existing[pathKey] = {
        content: String(row.content ?? ''),
        mtime: Number(row.mtime ?? Math.floor(Date.now() / 1000)),
        backups: Array.isArray(row.backups) ? [...row.backups] : [],
      };
      continue;
    }
    const row = asRecord(raw);
    existing[pathKey] = {
      content: String(row.content ?? ''),
      mtime: Number(row.mtime ?? Math.floor(Date.now() / 1000)),
      backups: [],
    };
  }
  session.modConfigs = existing;
  return existing;
}

function modConfigListPayload(store: Record<string, ModConfigEntry>) {
  const files = Object.entries(store)
    .map(([path, entry]) => ({
      path,
      size: Buffer.byteLength(entry.content, 'utf8'),
      mtime: entry.mtime,
      has_backup: (entry.backups?.length ?? 0) > 0,
      secret_hint: secretHintText(entry.content),
    }))
    .sort((a, b) => a.path.localeCompare(b.path));
  return { files };
}

function modConfigReadPayload(pathParam: string, entry: ModConfigEntry) {
  const base = {
    path: pathParam,
    content: entry.content,
    mtime: entry.mtime,
    size: Buffer.byteLength(entry.content, 'utf8'),
    secret_hint: secretHintText(entry.content),
    parse_warnings: [] as string[],
  };
  if (!pathParam.toLowerCase().endsWith('.toml')) {
    return { ...base, editor: 'raw' as const };
  }
  const pr = parseTomlForm(entry.content);
  if (pr.formOk) {
    return {
      ...base,
      editor: 'form' as const,
      fields: pr.fields,
      parse_warnings: pr.warnings,
    };
  }
  return {
    ...base,
    editor: 'raw' as const,
    parse_warnings: pr.warnings,
  };
}

function applyModJarOverrides(ops: Record<string, unknown>, session: Record<string, unknown>) {
  const overrides = asRecord(session.modJarOverrides);
  const entries = Object.entries(overrides);
  if (!entries.length) return;

  const patchList = (list: unknown) =>
    asArray<Record<string, unknown>>(list).map((row) => {
      const jar = String(row.jar_file ?? row.jar ?? '');
      const id = String(row.id ?? row.mod_id ?? '');
      const key = jarMatchKey(jar || id);
      const hit = entries.find(([k]) => k === key);
      if (!hit) return row;
      const ov = asRecord(hit[1]);
      return {
        ...row,
        disabled: Boolean(ov.disabled),
        jar_file: String(ov.jar_file ?? row.jar_file ?? row.jar ?? ''),
        jar: String(ov.jar_file ?? row.jar ?? row.jar_file ?? ''),
      };
    });

  const light = asRecord(ops.mods_light);
  if (light.mods) light.mods = patchList(light.mods);
  ops.mods_light = light;

  const inv = asRecord(ops.mods_inventory);
  if (inv.mods) inv.mods = patchList(inv.mods);
  if (Object.keys(inv).length) ops.mods_inventory = inv;
}

function setModJarOverride(session: Record<string, unknown>, jar: string, disabled: boolean) {
  const key = jarMatchKey(jar);
  if (!key) return { jar_before: jar, jar_after: jar };
  const jar_before = jarBaseName(jar);
  const jar_after = disabled ? toDisabledJar(jar_before) : toEnabledJar(jar_before);
  const overrides = { ...asRecord(session.modJarOverrides) };
  overrides[key] = { disabled, jar_file: jar_after };
  session.modJarOverrides = overrides;

  const ops = asRecord(session.opsCache ?? readJson('ops-cache.json'));
  const cloned = structuredClone(ops);
  applyModJarOverrides(cloned, session);
  session.opsCache = cloned;
  return { jar_before, jar_after };
}

function seedCrashAcks(session: Record<string, unknown>): Record<string, unknown> {
  if (session.crashAcks && typeof session.crashAcks === 'object') {
    return session.crashAcks as Record<string, unknown>;
  }
  const facts = asRecord(readJson('facts.json'));
  const optional = asRecord(facts.optional);
  const fromFacts = asRecord(optional.acknowledged_crashes);
  const acks: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(fromFacts)) {
    const bare = bareFile(k);
    const record = typeof v === 'string' ? { at: v } : asRecord(v);
    if (bare) {
      acks[bare] = record;
      acks[`crash-reports/${bare}`] = record;
    }
  }
  session.crashAcks = acks;
  return acks;
}

function setCrashAck(acks: Record<string, unknown>, file: string, reviewed: boolean) {
  const bare = bareFile(file);
  if (!bare) return;
  if (reviewed) {
    const record = { at: new Date().toISOString(), reviewed: true };
    acks[bare] = record;
    acks[`crash-reports/${bare}`] = record;
  } else {
    delete acks[bare];
    delete acks[`crash-reports/${bare}`];
    delete acks[file];
  }
}

function buildGrouped(session: Record<string, unknown>) {
  const acks = seedCrashAcks(session);
  const facts = asRecord(readJson('facts.json'));
  const optional = asRecord(facts.optional);
  const ops = asRecord(session.opsCache ?? readJson('ops-cache.json'));
  if (!session.opsCache) session.opsCache = structuredClone(ops);
  // Re-read external_kill from disk so regenerating mocks mid-session still surfaces it.
  const diskOps = asRecord(readJson('ops-cache.json'));
  if (diskOps.external_kill != null) {
    (session.opsCache as Record<string, unknown>).external_kill = structuredClone(diskOps.external_kill);
  }
  const crashes = asRecord(asRecord(session.opsCache).crashes);
  const summaries = asArray<CrashRow>(optional.crash_summaries);
  const entries = asArray<CrashRow>(crashes.entries);
  appendExternalKillRows(asRecord(session.opsCache), entries);
  const rows = mergeCrashRows(summaries, entries);
  const grouped = groupCrashes(rows, acks);
  const scanned_at = crashes.scanned_at ? String(crashes.scanned_at) : null;
  return { ...grouped, scanned_at, at: Date.now() };
}

function appendExternalKillRows(ops: Record<string, unknown>, entries: CrashRow[]) {
  const ek = asRecord(ops.external_kill);
  if (!ek || Object.keys(ek).length === 0) return;
  const row = externalKillToCrashRow(ek);
  if (row) entries.push(row);
  for (const recent of asArray<Record<string, unknown>>(ek.recent)) {
    const r = externalKillToCrashRow(recent);
    if (r) entries.push(r);
  }
}

function externalKillToCrashRow(ek: Record<string, unknown>): CrashRow | null {
  const killedAt = String(ek.killed_at || ek.detected_at || '');
  if (!killedAt) return null;
  const subtype = String(ek.subtype || '');
  const details: Record<string, unknown> = {};
  if (subtype) details.external_kill_subtype = subtype;
  if (ek.kernel_log_readable != null) details.kernel_log_readable = ek.kernel_log_readable;
  let mtime = 0;
  try {
    mtime = Math.floor(new Date(killedAt).getTime() / 1000);
  } catch {
    mtime = 0;
  }
  return {
    file: `external-kill-${killedAt}`,
    mtime,
    size: 0,
    source: 'external_kill',
    failure_kind: 'external_kill',
    subtype: subtype || undefined,
    display_label: ek.display_label,
    plain_english: ek.plain_english,
    likely_cause: ek.likely_cause,
    confidence: ek.confidence,
    fix_hints: ek.fix_hints,
    details,
  };
}

function syncOpsCrashesFromAcks(session: Record<string, unknown>) {
  const acks = seedCrashAcks(session);
  const ops = asRecord(session.opsCache ?? readJson('ops-cache.json'));
  const cloned = structuredClone(ops);
  // Re-read weekly_digest from disk so regenerating mocks mid-session still surfaces it.
  const diskOps = asRecord(readJson('ops-cache.json'));
  if (diskOps.weekly_digest != null) {
    cloned.weekly_digest = structuredClone(diskOps.weekly_digest);
  }
  // Seed integrity chips from disk when session inventory predates verify fields;
  // keep session row.verify when already present (Verify now mutations).
  if (diskOps.backups_live != null) {
    const diskLive = asRecord(diskOps.backups_live);
    const sessionLive = asRecord(cloned.backups_live);
    const diskInv = asArray<Record<string, unknown>>(diskLive.inventory);
    const sessInv = asArray<Record<string, unknown>>(sessionLive.inventory);
    const diskByKey = new Map(
      diskInv.map((r) => [String(r.path ?? r.file ?? r.filename ?? ''), r] as const),
    );
    const inventory =
      sessInv.length > 0
        ? sessInv.map((row) => {
            if (row.verify != null) return row;
            const key = String(row.path ?? row.file ?? row.filename ?? '');
            const diskRow = diskByKey.get(key);
            if (diskRow?.verify == null) return row;
            return { ...row, verify: structuredClone(diskRow.verify) };
          })
        : structuredClone(diskInv);
    cloned.backups_live = {
      ...structuredClone(diskLive),
      ...sessionLive,
      inventory,
    };
  }
  const crashes = asRecord(cloned.crashes);
  const entries = asArray<Record<string, unknown>>(crashes.entries).map((e) => {
    const file = String(e.file || '');
    const reviewed =
      !!acks[bareFile(file)] || !!acks[`crash-reports/${bareFile(file)}`] || !!acks[file];
    return { ...e, reviewed };
  });
  crashes.entries = entries;
  const grouped = groupCrashes(entries as CrashRow[], acks);
  crashes.unreviewed = grouped.unreviewed;
  crashes.unreviewed_groups = grouped.unreviewed_groups;
  crashes.count = grouped.count;
  cloned.crashes = crashes;
  session.opsCache = cloned;
  return cloned;
}

function syncIssuesLiveFromAcks(session: Record<string, unknown>) {
  const acks = (session.acks as Record<string, unknown>) ?? {};
  const ops = asRecord(session.opsCache ?? readJson('ops-cache.json'));
  const cloned = structuredClone(ops);
  // Re-read pack-trust + ledger fields from disk so mock regenerates mid-session still surface.
  const diskOps = asRecord(readJson('ops-cache.json'));
  if (Array.isArray(diskOps.issues_live)) {
    cloned.issues_live = structuredClone(diskOps.issues_live);
  }
  if (diskOps.issues_live_updated_at != null) {
    cloned.issues_live_updated_at = diskOps.issues_live_updated_at;
  }
  if (diskOps.mods_light != null) {
    cloned.mods_light = structuredClone(diskOps.mods_light);
  }
  if (diskOps.mods_inventory != null) {
    cloned.mods_inventory = structuredClone(diskOps.mods_inventory);
  }
  applyModJarOverrides(cloned, session);
  if (diskOps.external_kill != null) {
    cloned.external_kill = structuredClone(diskOps.external_kill);
  }
  if (diskOps.world_pressure != null) {
    cloned.world_pressure = structuredClone(diskOps.world_pressure);
  }
  if (diskOps.join_clinic != null) {
    cloned.join_clinic = structuredClone(diskOps.join_clinic);
  }
  // Prefer disk right_now so new preview signals (e.g. join_clinic) appear without restarting Vite.
  if (diskOps.right_now != null) {
    cloned.right_now = structuredClone(diskOps.right_now);
  }
  const rows = asArray<Record<string, unknown>>(cloned.issues_live).map((row) => {
    const id = String(row.id || row.key || '');
    const keys = [id, id.startsWith('issue:') ? id : `issue:${id}`, String(row.key || '')].filter(Boolean);
    const reviewed = keys.some((k) => acks[k] != null);
    if (!reviewed) return row;
    return { ...row, status: 'reviewed' };
  });
  // Preview: drop BACKUP_VERIFY_FAILED when newest archive verify is healthy (Verify now).
  const newestVerify = String(
    asRecord(asArray<Record<string, unknown>>(asRecord(cloned.backups_live).inventory)[0]?.verify).status ??
      '',
  );
  cloned.issues_live = rows.filter((row) => {
    if (String(row.id ?? row.key ?? '') !== 'BACKUP_VERIFY_FAILED') return true;
    if (!newestVerify) return true;
    return newestVerify === 'broken' || newestVerify === 'suspicious';
  });

  // Mark matching mod_issues resolved so peeks / Live signals clear
  const modBlock = asRecord(cloned.mod_issues);
  const modEntries = asArray<Record<string, unknown>>(modBlock.entries).map((e) => {
    const modId = String(e.mod_id || e.id || '');
    if (modId && acks[`mod:${modId}`] != null) return { ...e, resolved: true };
    return e;
  });
  if (modBlock.entries || modEntries.length) {
    const active = modEntries.filter((e) => !e.resolved).length;
    cloned.mod_issues = { ...modBlock, entries: modEntries, active_count: active };
  }

  const lagBlock = asRecord(cloned.lag_issues);
  const lagEntries = asArray<Record<string, unknown>>(lagBlock.entries).map((e) => {
    const id = String(e.incident_id || e.id || '');
    if (id && acks[`lag:${id}`] != null) return { ...e, resolved: true };
    return e;
  });
  if (lagBlock.entries || lagEntries.length) {
    const active = lagEntries.filter((e) => !e.resolved).length;
    cloned.lag_issues = { ...lagBlock, entries: lagEntries, active_count: active };
  }

  if (acks.log_stale != null) {
    const ls = asRecord(cloned.log_stale);
    cloned.log_stale = { ...ls, active: false };
  }

  // Rebuild right_now signals without reviewed-backed alerts
  const rn = asRecord(cloned.right_now);
  const signals = asArray<Record<string, unknown>>(rn.signals).filter((s) => {
    const type = String(s.type || '').toLowerCase();
    if (type === 'lag') return asArray<Record<string, unknown>>(asRecord(cloned.lag_issues).entries).some((e) => !e.resolved);
    if (type === 'mod_errors' || type === 'mod_issues') {
      return asArray<Record<string, unknown>>(asRecord(cloned.mod_issues).entries).some((e) => !e.resolved);
    }
    if (type === 'log_stale') return !!asRecord(cloned.log_stale).active;
    return true;
  });
  cloned.right_now = { ...rn, signals };

  session.opsCache = cloned;
  return cloned;
}

function syncOverviewMetaFromSession(session: Record<string, unknown>) {
  const meta = structuredClone(asRecord(readJson('overview-meta.json') ?? {}));
  syncIssuesLiveFromAcks(session);
  const ops = syncOpsCrashesFromAcks(session);
  const crashes = asRecord(asRecord(ops.crashes));
  const unreviewed = Number(crashes.unreviewed ?? 0);
  const scorecard = asRecord(meta.scorecard);
  const scCrashes = asRecord(scorecard.crashes);
  scCrashes.unreviewed = unreviewed;
  scorecard.crashes = scCrashes;
  if (unreviewed > 0) {
    scorecard.grade = 'critical';
    scorecard.grade_word = 'Critical';
    const crashReason = {
      code: 'unreviewed_crashes',
      severity: 'critical',
      message: `${unreviewed} unreviewed crash report${unreviewed === 1 ? '' : 's'}`,
      tab: 'crashes',
    };
    const existing = Array.isArray(scorecard.grade_reasons) ? [...(scorecard.grade_reasons as unknown[])] : [];
    const idx = existing.findIndex((r) => asRecord(r).code === 'unreviewed_crashes');
    if (idx >= 0) existing[idx] = crashReason;
    else existing.unshift(crashReason);
    scorecard.grade_reasons = existing;
  } else {
    if (Array.isArray(scorecard.grade_reasons)) {
      scorecard.grade_reasons = (scorecard.grade_reasons as unknown[]).filter(
        (r) => asRecord(r).code !== 'unreviewed_crashes',
      );
    }
    if (String(scorecard.grade).toLowerCase() === 'critical') {
      // Drop critical once crashes are cleared; keep degraded/healthy from fixture otherwise
      const lowTps = Number(asRecord(scorecard.performance).low_tps_minutes_24h ?? 0);
      if (lowTps > 0) {
        scorecard.grade = 'degraded';
        scorecard.grade_word = 'Degraded';
      } else {
        scorecard.grade = 'healthy';
        scorecard.grade_word = 'Healthy';
      }
    }
  }
  meta.scorecard = scorecard;
  meta.health_grade = scorecard.grade === 'critical' ? 'F' : scorecard.grade === 'degraded' ? 'C' : 'A';
  if (meta.crash_tldr && typeof meta.crash_tldr === 'object') {
    (meta.crash_tldr as Record<string, unknown>).unreviewed = unreviewed;
  }
  // Mirror filtered right_now from ops
  if (ops.right_now) meta.right_now = structuredClone(ops.right_now);
  // Keep advisor previews fresh when mock data is regenerated without restarting Vite.
  const freshMeta = asRecord(readJson('overview-meta.json') ?? {});
  if (freshMeta.safe_restart) meta.safe_restart = structuredClone(freshMeta.safe_restart);
  if (freshMeta.restart_hygiene) meta.restart_hygiene = structuredClone(freshMeta.restart_hygiene);
  session.overviewMeta = meta;
  return meta;
}

function jsonRes(status: number, body: unknown): FixtureResponse {
  return {
    status,
    contentType: 'application/json; charset=utf-8',
    body: JSON.stringify(body),
  };
}

function previewRoleFromUrl(url: string): string {
  try {
    const fromUrl = new URL(url, 'http://127.0.0.1').searchParams.get('role');
    if (fromUrl && ['owner', 'admin', 'viewer'].includes(fromUrl)) return fromUrl;
  } catch {
    /* ignore */
  }
  return 'owner';
}


/**
 * Preview stand-in for a published intelligence pack. Rule fields match the jar's
 * intelPackDisplayJson (id, kind, type). Types are ones sprints 21-22 can reword.
 */
function previewIntelPacks(): Record<string, unknown> {
  return {
    url_configured: true,
    source: 'published',
    updated_at: new Date(Date.now() - 9 * 3_600_000).toISOString(),
    packs: [
      {
        pack_id: 'watchtower-published',
        version: '2026.10.1',
        rules: [
          { id: 'world-pressure-item-storm', kind: 'issue', type: 'item_storm' },
          { id: 'join-channel-mismatch', kind: 'issue', type: 'mismatched_channel' },
          { id: 'client-mod-on-server', kind: 'issue', type: 'CLIENT_ON_SERVER' },
          { id: 'crash-mod-runtime-steps', kind: 'crash', type: 'mod_runtime' },
        ],
      },
    ],
  };
}

/** Preview: ?mutate=1 grants mods.mutate to admin sessions. */
function previewMutateFromUrl(url: string): boolean {
  try {
    const v = new URL(url, 'http://127.0.0.1').searchParams.get('mutate');
    return v === '1' || v === 'true' || v === 'yes';
  } catch {
    return false;
  }
}

const PREVIEW_ACCOUNT_CAPS: Array<{ capId: string; patchKey: string; rowFlag: string }> = [
  { capId: 'mods.mutate', patchKey: 'mods_mutate', rowFlag: 'mods_mutate' },
  { capId: 'mods.disable', patchKey: 'mods_disable', rowFlag: 'mods_disable' },
  { capId: 'mods.config', patchKey: 'mods_config', rowFlag: 'mods_config' },
  { capId: 'crashes.review', patchKey: 'crashes_review', rowFlag: 'crashes_review' },
  { capId: 'support.compose', patchKey: 'support_compose', rowFlag: 'support_compose' },
];

const ALL_PREVIEW_CAP_IDS = PREVIEW_ACCOUNT_CAPS.map((c) => c.capId);

type PreviewCapabilitySession = {
  capabilities: string[];
  can_mutate_mods: boolean;
  can_disable_mods: boolean;
  can_edit_configs: boolean;
  can_review_crashes: boolean;
  can_compose_support: boolean;
};

function accountCapGranted(
  capId: string,
  rowFlag: string,
  role: string,
  url: string,
  account?: Record<string, unknown> | null,
  fromAccount?: string[],
): boolean {
  if (account?.[rowFlag] === true) return true;
  if (fromAccount?.includes(capId)) return true;
  if (capId === 'mods.mutate' && role === 'admin' && previewMutateFromUrl(url)) return true;
  return false;
}

function previewCapabilities(
  role: string,
  url: string,
  account?: Record<string, unknown> | null,
): PreviewCapabilitySession {
  if (role === 'owner') {
    return {
      capabilities: ALL_PREVIEW_CAP_IDS,
      can_mutate_mods: true,
      can_disable_mods: true,
      can_edit_configs: true,
      can_review_crashes: true,
      can_compose_support: true,
    };
  }
  const fromAccount = Array.isArray(account?.capabilities)
    ? account!.capabilities.filter((c): c is string => typeof c === 'string')
    : [];
  let capabilities = [...fromAccount];
  for (const { capId, rowFlag } of PREVIEW_ACCOUNT_CAPS) {
    const grant = accountCapGranted(capId, rowFlag, role, url, account, fromAccount);
    capabilities = grant
      ? capabilities.includes(capId)
        ? capabilities
        : [...capabilities, capId]
      : capabilities.filter((c) => c !== capId);
  }
  capabilities = Array.from(new Set(capabilities));
  return {
    capabilities,
    can_mutate_mods: capabilities.includes('mods.mutate'),
    can_disable_mods: capabilities.includes('mods.disable'),
    can_edit_configs: capabilities.includes('mods.config'),
    can_review_crashes: capabilities.includes('crashes.review'),
    can_compose_support: capabilities.includes('support.compose'),
  };
}

function syncAccountCapabilityFlags(a: Record<string, unknown>): Record<string, unknown> {
  const role = String(a.role || '');
  const owner = role === 'owner';
  const caps = Array.isArray(a.capabilities)
    ? a.capabilities.filter((c): c is string => typeof c === 'string')
    : [];
  let nextCaps = [...caps];
  const out: Record<string, unknown> = { ...a };
  for (const { capId, rowFlag } of PREVIEW_ACCOUNT_CAPS) {
    const has = owner || a[rowFlag] === true || caps.includes(capId);
    out[rowFlag] = has;
    if (has && !nextCaps.includes(capId)) nextCaps.push(capId);
  }
  out.capabilities = nextCaps;
  return out;
}

function accountCapabilityPatchTouched(body: Record<string, unknown>): boolean {
  if (body.capabilities !== undefined) return true;
  return PREVIEW_ACCOUNT_CAPS.some(({ patchKey }) => body[patchKey] !== undefined);
}

type PreviewMutateJob = {
  id: string;
  kind: string;
  state: string;
  mod_id?: string;
  version_id?: string;
  created_at: string;
  updated_at: string;
  actor_name: string;
  steps: unknown[];
  error?: string;
};

function mutateJobs(session: FixtureSession): Map<string, PreviewMutateJob> {
  const bag = session as { _mutateJobs?: Map<string, PreviewMutateJob> };
  if (!bag._mutateJobs) bag._mutateJobs = new Map();
  return bag._mutateJobs;
}

function beginPreviewMutateJob(
  session: FixtureSession,
  kind: string,
  extras: Partial<PreviewMutateJob> = {},
): PreviewMutateJob {
  const now = new Date().toISOString();
  const job: PreviewMutateJob = {
    id: 'mut_preview_' + Math.random().toString(36).slice(2, 10),
    kind,
    state: 'queued',
    created_at: now,
    updated_at: now,
    actor_name: 'preview',
    steps: [],
    ...extras,
  };
  mutateJobs(session).set(job.id, job);
  session.mutateNeedsRestart = true;
  session.activeMutateJobId = job.id;
  const stages = ['fetching', 'verifying', 'backing_up', 'applying', 'done'];
  let i = 0;
  const tick = () => {
    const cur = mutateJobs(session).get(job.id);
    if (!cur || cur.state === 'done' || cur.state === 'failed') return;
    cur.state = stages[i] || 'done';
    cur.updated_at = new Date().toISOString();
    i += 1;
    if (i < stages.length) setTimeout(tick, 350);
    else {
      cur.state = 'done';
      session.activeMutateJobId = null;
    }
  };
  setTimeout(tick, 200);
  return job;
}

function enrichAccountsMutate(accounts: Record<string, unknown>[]): Record<string, unknown>[] {
  return accounts.map((a) => syncAccountCapabilityFlags(a));
}

function seedAccounts(session: Record<string, unknown>): Record<string, unknown>[] {
  if (Array.isArray(session.accounts)) {
    return enrichAccountsMutate(session.accounts as Record<string, unknown>[]);
  }
  const file = asRecord(readJson('accounts.json'));
  const accounts = asArray<Record<string, unknown>>(file.accounts).map((a) => ({ ...a }));
  session.accounts = enrichAccountsMutate(accounts);
  return session.accounts as Record<string, unknown>[];
}

function ownerCount(accounts: Record<string, unknown>[]): number {
  return accounts.filter((a) => String(a.role) === 'owner' && !a.disabled).length;
}

function validUsername(name: string): boolean {
  return /^[a-zA-Z0-9_-]{3,32}$/.test(name);
}

function sparkProfileFor(requested: string): Record<string, unknown> | null {
  const mocks = asRecord(readJson('spark-profile-mocks.json'));
  const profiles = asRecord(mocks.profiles);
  const exact = profiles[requested];
  if (exact) return asRecord(exact);
  const requestedFile = requested.replaceAll('\\', '/').split('/').pop()?.toLowerCase() || '';
  const matched = Object.entries(profiles).find(([profilePath, value]) => {
    const row = asRecord(value);
    return (
      profilePath.toLowerCase() === requested.toLowerCase() ||
      profilePath.toLowerCase().endsWith(`/${requestedFile}`) ||
      String(row.source_file || '').toLowerCase() === requestedFile
    );
  });
  return matched ? asRecord(matched[1]) : null;
}

function sparkTreeKeyFor(requested: string): string | null {
  const index = asRecord(readJson('spark-tree-index.json'));
  if (index[requested]) return String(index[requested]);
  const profile = sparkProfileFor(requested);
  if (!profile) return null;
  const sourcePath = String(profile.source_path || '');
  if (sourcePath && index[sourcePath]) return String(index[sourcePath]);
  const file = String(profile.source_file || requested.replaceAll('\\', '/').split('/').pop() || '');
  const key = file.replace(/\.sparkprofile$/i, '').toLowerCase();
  const guess = `${key}.tree.json.gz`;
  return existsSync(join(TREE_DIR, guess)) ? guess : null;
}

function loadFullSparkTree(requested: string): Record<string, unknown> | null {
  const treeFile = sparkTreeKeyFor(requested);
  if (!treeFile) return null;
  const cached = fullTreeCache.get(treeFile);
  if (cached) return cached;
  const path = join(TREE_DIR, treeFile);
  if (!existsSync(path)) return null;
  try {
    const raw = gunzipSync(readFileSync(path));
    const parsed = asRecord(JSON.parse(raw.toString('utf8')));
    fullTreeCache.set(treeFile, parsed);
    return parsed;
  } catch (error) {
    console.warn(`[fixture-api] failed to load full tree ${treeFile}:`, error);
    return null;
  }
}

function filteredFixtureTree(
  profile: Record<string, unknown>,
  url: URL,
  requestedPath: string,
): Record<string, unknown> {
  const full = loadFullSparkTree(requestedPath);
  const sourceTree = full
    ? structuredClone(full)
    : structuredClone(asRecord(profile.call_tree));
  const search = (url.searchParams.get('search') || '').toLowerCase();
  const source = (url.searchParams.get('source') || '').toLowerCase();
  const minShare = Number(url.searchParams.get('min_share') || 0);
  const maxNodes = Math.max(25, Math.min(250_000, Number(url.searchParams.get('max_nodes') || 250_000)));
  const requestedThread = (url.searchParams.get('thread') || '').toLowerCase();
  const hasFilter = Boolean(search || source || minShare || requestedThread || url.searchParams.get('window'));

  // No filter: serve the full tree as-is (live parity).
  if (!hasFilter && Number(sourceTree.nodes_emitted || 0) <= maxNodes) {
    sourceTree.query_applied = false;
    return sourceTree;
  }

  let emitted = 0;
  let truncated = sourceTree.truncated === true;
  const filterNode = (value: unknown): Record<string, unknown> | null => {
    if (emitted >= maxNodes) {
      truncated = true;
      return null;
    }
    const row = asRecord(value);
    const children = asArray<unknown>(row.children)
      .map(filterNode)
      .filter((child): child is Record<string, unknown> => Boolean(child));
    const haystack = [
      row.class,
      row.method,
      row.name,
      row.mod_id,
      row.source,
    ].map((part) => String(part || '').toLowerCase()).join(' ');
    const share = Math.max(Number(row.own_pct || 0), Number(row.involvement_pct || 0));
    const direct =
      (!search || haystack.includes(search)) &&
      (!source || String(row.mod_id || row.source || '').toLowerCase().includes(source)) &&
      (!Number.isFinite(minShare) || share >= minShare);
    if (!direct && !children.length) return null;
    emitted += 1;
    return { ...row, children };
  };
  sourceTree.threads = asArray<unknown>(sourceTree.threads)
    .filter((value) => {
      if (!requestedThread) return true;
      const row = asRecord(value);
      return [row.id, row.name].some((part) => String(part || '').toLowerCase() === requestedThread);
    })
    .map(filterNode)
    .filter(Boolean);
  sourceTree.nodes_emitted = emitted;
  sourceTree.truncated = truncated;
  sourceTree.query_applied = hasFilter;
  return sourceTree;
}

export function createFixtureSession(): FixtureSession {
  return {
    signedIn: false,
    settings: null,
    acks: {},
    crashAcks: null,
    opsCache: null,
    suppressions: [],
    theme: 'dark',
    baselineRegression: null,
    backupTestRestore: {},
  };
}

type PreviewModrinthJob = {
  running: boolean;
  success: boolean | null;
  stage: string;
  stage_label: string;
  stage_detail: string;
  progress: { done: number; total: number };
  stats?: Record<string, unknown>;
  error?: string;
};

const previewModrinthJobs = new WeakMap<object, PreviewModrinthJob>();

const dismissedInbox = new Set<string>();

function getPreviewModsDir(): string | null {
  const raw = String(process.env.PREVIEW_MODS_DIR || '').trim();
  return raw || null;
}

/** Cached PREVIEW_MODS_DIR inventory — avoid re-walking / tar-listing jars every request. */
let previewModsCache: { dir: string; mods: Record<string, unknown>[] } | null = null;

function previewRunningModsFromEnv(): Record<string, unknown>[] | null {
  const dir = getPreviewModsDir();
  if (!dir) return null;
  if (previewModsCache && previewModsCache.dir === dir) return previewModsCache.mods;
  const started = Date.now();
  const loaded = loadPreviewModsFromDir(dir, { nested: false });
  const mods = toFixtureRunningMods(loaded) as Record<string, unknown>[];
  applyPreviewModrinthCategoryStubs(mods);
  const withDeps = mods.filter((m) => Array.isArray(m.dependencies) && m.dependencies.length).length;
  const withCats = mods.filter((m) => Array.isArray(m.modrinth_categories) && m.modrinth_categories.length).length;
  console.info(
    `[preview-mods] ${dir} → ${mods.length} jars, ${withDeps} with TOML/fabric deps, ${withCats} category stubs (${Date.now() - started}ms)`,
  );
  previewModsCache = { dir, mods };
  return mods;
}

function applyPreviewModsOverlay(ops: Record<string, unknown>): Record<string, unknown> {
  const mods = previewRunningModsFromEnv();
  if (!mods?.length) return ops;
  const dir = getPreviewModsDir();
  ops.running_mods = {
    scanned_at: new Date().toISOString(),
    count: mods.length,
    preview_mods_dir: dir,
    mods,
  };
  const light = asRecord(ops.mods_light);
  if (Object.keys(light).length) {
    light.mods = mods;
    ops.mods_light = light;
  }
  return ops;
}

function applyPreviewFactsModsOverlay(facts: Record<string, unknown>): Record<string, unknown> {
  const mods = previewRunningModsFromEnv();
  if (!mods?.length) return facts;
  const optional = asRecord(facts.optional ?? facts);
  optional.mods = mods.map((m) => ({ ...m }));
  if (facts.optional && typeof facts.optional === 'object') {
    (facts as { optional: Record<string, unknown> }).optional = optional;
  }
  return facts;
}

async function startPreviewModrinthJob(session: FixtureSession): Promise<PreviewModrinthJob> {
  const existing = previewModrinthJobs.get(session);
  if (existing?.running) return existing;

  const job: PreviewModrinthJob = {
    running: true,
    success: null,
    stage: 'hash',
    stage_label: 'Hashing jars',
    stage_detail: 'Starting…',
    progress: { done: 0, total: 1 },
  };
  previewModrinthJobs.set(session, job);
  session.modrinth = { running: true, success: null, stage: 'hash' };

  void (async () => {
    try {
      const dir = getPreviewModsDir();
      if (!dir) throw new Error('PREVIEW_MODS_DIR is not set');
      // @ts-ignore
      const { loadPreviewModsFromDir } = await import('./preview-mods-dir.mjs');
      // @ts-ignore
      const { runPreviewModrinthScan } = await import('./preview-modrinth-scan.mjs');
      const mods = loadPreviewModsFromDir(dir);
      if (!mods.length) throw new Error(`No jars found in ${dir}`);

      job.progress = { done: 0, total: mods.length };
      const result = await runPreviewModrinthScan({
        mods,
        onProgress: (p: any) => {
          job.stage = String(p.stage || job.stage);
          job.stage_label = String(p.stage_label || job.stage_label);
          job.stage_detail = String(p.stage_detail || '');
          if (p.progress && typeof p.progress === 'object') {
            job.progress = {
              done: Number((p.progress as { done?: number }).done || 0),
              total: Number((p.progress as { total?: number }).total || mods.length),
            };
          }
          session.modrinth = {
            running: true,
            success: null,
            stage: job.stage,
            progress: job.progress,
          };
        },
      });

      const ops = asRecord(session.opsCache ?? readJson('ops-cache.json'));
      const cloned = structuredClone(ops) as Record<string, unknown>;
      cloned.modrinth_scan = {
        updated_at: result.updated_at,
        mods: result.mods,
        updates: result.updates,
      };
      session.opsCache = cloned;

      job.running = false;
      job.success = true;
      job.stage = 'done';
      job.stage_label = 'Done';
      job.stage_detail = `Matched ${result.stats.matched}/${result.stats.jars_considered}`;
      job.progress = {
        done: Number(result.stats.jars_considered || 1),
        total: Number(result.stats.jars_considered || 1),
      };
      job.stats = {
        ...(result.stats as Record<string, unknown>),
        outdated: Array.isArray(result.updates) ? result.updates.length : result.stats.updates,
      };
      session.modrinth = {
        running: false,
        success: true,
        stage: 'done',
        stats: job.stats,
        last_run: { finished_at: result.updated_at, success: true },
      };
    } catch (err) {
      const message = err instanceof Error ? err.message : String(err);
      job.running = false;
      job.success = false;
      job.stage = 'error';
      job.stage_label = 'Scan failed';
      job.stage_detail = message;
      job.error = message;
      session.modrinth = { running: false, success: false, stage: 'error', error: message };
    }
  })();

  return job;
}


export async function handleFixtureRequest(
  session: FixtureSession,
  methodRaw: string,
  url: string,
  requestBody?: unknown,
): Promise<FixtureResponse | null> {
  if (!url.startsWith('/api/')) return null;

  const pathOnly = url.split('?')[0]!;
  const method = (methodRaw || 'GET').toUpperCase();

  try {

          // Static fixture maps
          const map: Record<string, string> = {
            '/api/live': 'live-envelope.json',
            '/api/issues/peek': 'issues-peek.json',
            '/api/reports/index': 'reports-index.json',
            '/api/facts': 'facts.json',
            '/api/update/check': 'update-check.json',
            '/api/mods/forensics/status': 'forensics-status.json',
            '/api/forensics/status': 'forensics-status.json',
            '/api/forensics/config-health': 'forensics-config-health.json',
            '/api/spark/profiles': 'spark-profiles.json',
            '/api/logs/list': 'logs-index.json',
            '/api/logs/index': 'logs-index.json',
            '/api/incidents': 'incidents-index.json',
            '/api/data-sources': 'data-sources.json',
            '/api/config': 'preview-settings.json',
            '/api/accounts': 'accounts.json',
            '/api/audit-log': 'audit-log.json',
          };

          if (method === 'GET' && pathOnly === '/api/inbox') {
            const items = [
              {
                id: 'crash:preview-watchdog',
                kind: 'crash_group',
                title: 'Watchdog (1×)',
                body: 'One unreviewed crash group in the preview fixture.',
                href: '?tab=crashes&group=preview-watchdog',
                severity: 'warning',
                meta: { fingerprint: 'preview-watchdog', count: 1, unreviewed: 1 },
              },
              {
                id: 'update',
                kind: 'update_check',
                title: 'WatchTower update available',
                body: 'A newer build is on Modrinth.',
                href: '?tab=settings&panel=about',
                severity: 'warning',
                meta: { current: '1.2.0-beta.2', latest_version: '1.2.0-beta.2' },
              },
            ].filter((row) => !dismissedInbox.has(row.id));
            return jsonRes(200, { items });
          }

          if (method === 'POST' && pathOnly === '/api/inbox/dismiss') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const id = typeof body.id === 'string' ? body.id : '';
            if (!id) return jsonRes(400, { error: 'Missing id' });
            dismissedInbox.add(id);
            return jsonRes(200, { ok: true });
          }

          if (method === 'GET' && pathOnly === '/api/overview/meta') {
            return jsonRes(200, syncOverviewMetaFromSession(session));
          }

          if (method === 'GET' && pathOnly === '/api/spark/profile') {
            const requested = new URL(url, 'http://127.0.0.1').searchParams.get('path') || '';
            const profile = sparkProfileFor(requested);
            if (profile) return jsonRes(200, profile);
            return jsonRes(404, {
              error: 'spark_profile_missing',
              path: requested,
            });
          }

          if (method === 'GET' && pathOnly === '/api/spark/tree') {
            const requestUrl = new URL(url, 'http://127.0.0.1');
            const requested = requestUrl.searchParams.get('path') || '';
            const profile = sparkProfileFor(requested);
            if (!profile) return jsonRes(404, { error: 'spark_profile_missing', path: requested });
            const tree = filteredFixtureTree(profile, requestUrl, requested);
            return jsonRes(200, {
              analysis_version: profile.analysis_version || 1,
              source_path: requested,
              tree,
              truncated: tree.truncated === true,
              returned_nodes: tree.nodes_emitted || 0,
            });
          }

          if (method === 'GET' && pathOnly === '/api/spark/compare') {
            const requestUrl = new URL(url, 'http://127.0.0.1');
            const baselinePath = requestUrl.searchParams.get('baseline') || '';
            const targetPath = requestUrl.searchParams.get('target') || '';
            const baseline = sparkProfileFor(baselinePath);
            const target = sparkProfileFor(targetPath);
            if (!baseline || !target) return jsonRes(404, { error: 'spark_profile_missing' });
            const baselineMode = String(baseline.mode || 'execution');
            const targetMode = String(target.mode || 'execution');
            const compatible = baselineMode === targetMode;
            return jsonRes(200, {
              compatible,
              normalization: 'share_and_capture_context',
              warnings: compatible ? [] : [`Sampler modes differ (${baselineMode} vs ${targetMode}).`],
              baseline: { source_path: baselinePath, mode: baselineMode, context: baseline.context },
              target: { source_path: targetPath, mode: targetMode, context: target.context },
            });
          }

          if (method === 'POST' && pathOnly === '/api/spark/import') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const requestedUrl = String(body.url || '').trim();
            if (!/^https?:\/\/spark\.lucko\.me\//i.test(requestedUrl)) {
              return jsonRes(400, {
                error: 'invalid_spark_url',
                message: 'Expected a https://spark.lucko.me/… profile URL',
              });
            }
            const sparkIndex = asRecord(readJson('spark-profiles.json'));
            const mocks = asRecord(readJson('spark-profile-mocks.json'));
            const profiles = asRecord(mocks.profiles);
            const profileId = new URL(requestedUrl).pathname.split('/').filter(Boolean)[0]?.toLowerCase() || '';
            const matched = Object.entries(profiles).find(([profilePath, value]) => {
              const row = asRecord(value);
              return (
                profilePath.toLowerCase().includes(profileId) ||
                String(row.spark_viewer_url || '').toLowerCase().includes(`/${profileId}`)
              );
            });
            const fallbackPath = String(sparkIndex.report_profile_path || Object.keys(profiles)[0] || '');
            const profilePath = matched?.[0] || fallbackPath;
            const profile = asRecord(matched?.[1] ?? profiles[profilePath]);
            return jsonRes(200, {
              ok: true,
              preview: true,
              simulated: true,
              requested_url: requestedUrl,
              profile_path: profilePath,
              profile,
            });
          }

          if (method === 'POST' && pathOnly === '/api/spark/upload') {
            const raw =
              typeof requestBody === 'string'
                ? requestBody
                : requestBody != null
                  ? JSON.stringify(requestBody)
                  : '';
            if (!raw.length) return jsonRes(400, { error: 'empty_upload' });
            const sparkIndex = asRecord(readJson('spark-profiles.json'));
            const fallbackPath = String(sparkIndex.report_profile_path || '');
            const profile = sparkProfileFor(fallbackPath);
            return jsonRes(201, {
              ok: true,
              preview: true,
              simulated: true,
              source_path: fallbackPath,
              profile,
            });
          }

          if (method === 'GET' && pathOnly === '/api/reports/latest') {
            const facts = readJson('facts.json');
            if (!facts) {
              return jsonRes(404, { error: 'no_report' });
            }
            applyPreviewFactsModsOverlay(facts as Record<string, unknown>);
            const briefPath = join(DATA, 'brief.txt');
            const brief = existsSync(briefPath) ? readFileSync(briefPath, 'utf8') : null;
            return jsonRes(200, {
              facts_path: 'data/facts.json',
              facts,
              ...(brief
                ? { brief_path: 'data/brief.txt', brief }
                : {}),
            });
          }

          if (method === 'GET' && pathOnly === '/api/intel/packs') {
            return jsonRes(200, previewIntelPacks());
          }

          if (method === 'POST' && pathOnly === '/api/intel/packs/check') {
            // Preview has no network. It answers like a server whose published pack is already current.
            return jsonRes(200, {
              ok: true,
              applied: false,
              skipped: false,
              message: 'Preview: no check was made. This sample pack stands in for a published one.',
              ...previewIntelPacks(),
            });
          }

          if (method === 'GET' && pathOnly === '/api/ops-cache') {
            seedCrashAcks(session);
            syncIssuesLiveFromAcks(session);
            return jsonRes(200, applyPreviewModsOverlay(syncOpsCrashesFromAcks(session)));
          }

          if (method === 'GET' && pathOnly === '/api/activity') {
            const u = new URL(url, 'http://127.0.0.1');
            const hours = Number(u.searchParams.get('hours') || 24);
            const ops = asRecord(session.opsCache ?? readJson('ops-cache.json'));
            const activity = asRecord(ops.activity);
            const events = Array.isArray(activity.events) ? activity.events : [];
            return jsonRes(200, {
              events,
              hours,
              count: events.length,
              incident_stories: [],
            });
          }

          if (method === 'POST' && pathOnly === '/api/activity/scan') {
            return jsonRes(200, {
              scanned_at: new Date().toISOString(),
              new_count: 0,
              events: [],
            });
          }

          if (method === 'POST' && pathOnly === '/api/incidents/pin') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<
              string,
              unknown
            >;
            return jsonRes(200, {
              id: 'preview-pin',
              incident: { id: 'preview-pin', note: body.note || null },
            });
          }

          if (method === 'GET' && pathOnly === '/api/crashes') {
            return jsonRes(200, buildGrouped(session));
          }

          if (method === 'GET' && pathOnly === '/api/crashes/acks') {
            return jsonRes(200, { acknowledged_crashes: seedCrashAcks(session) });
          }

          if (method === 'POST' && pathOnly === '/api/crashes/ack') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const file = String(body.file || '');
            const reviewed = body.reviewed !== false && body.ack !== false;
            const acks = seedCrashAcks(session);
            setCrashAck(acks, file, reviewed);
            session.crashAcks = acks;
            syncOpsCrashesFromAcks(session);
            syncOverviewMetaFromSession(session);
            return jsonRes(200, {
              ok: true,
              acknowledged_crashes: acks,
              ...buildGrouped(session),
            });
          }

          if (method === 'POST' && pathOnly === '/api/crashes/acknowledge-all') {
            const acks = seedCrashAcks(session);
            const grouped = buildGrouped(session);
            let acknowledged = 0;
            for (const g of grouped.groups) {
              for (const m of g.members) {
                if (!m.acknowledged && m.file) {
                  setCrashAck(acks, m.file, true);
                  acknowledged += 1;
                }
              }
            }
            session.crashAcks = acks;
            syncOpsCrashesFromAcks(session);
            syncOverviewMetaFromSession(session);
            return jsonRes(200, {
              ok: true,
              acknowledged,
              acknowledged_crashes: acks,
              ...buildGrouped(session),
            });
          }

          if (method === 'GET' && pathOnly === '/api/mods/icon') {
            const id = new URL(url, 'http://127.0.0.1').searchParams.get('id') || '';
            const dir = getPreviewModsDir();
            const mods = previewRunningModsFromEnv();
            const buf = dir && mods ? readPreviewModIcon(dir, mods, id) : null;
            if (!buf) return { status: 404, contentType: 'text/plain', body: 'No icon' };
            return { status: 200, contentType: 'image/png', body: buf as Buffer };
          }

          if (method === 'POST' && pathOnly === '/api/mods/scan') {
            return jsonRes(200, {
              ok: true,
              preview: true,
              scanned: true,
              message: 'Fixture mods scan complete',
            });
          }


          if (method === 'GET' && pathOnly === '/api/mods/mutate/status') {
            const activeId = typeof session.activeMutateJobId === 'string' ? session.activeMutateJobId : null;
            const job = activeId ? mutateJobs(session).get(activeId) : null;
            return jsonRes(200, {
              busy: !!job && job.state !== 'done' && job.state !== 'failed',
              job_id: job?.id,
              kind: job?.kind,
              state: job?.state,
              actor: job?.actor_name,
              mod_id: job?.mod_id,
              needs_restart: session.mutateNeedsRestart === true,
              live_server: true,
            });
          }

          if (method === 'GET' && pathOnly === '/api/mods/mutate/versions') {
            const modId = new URL(url, 'http://127.0.0.1').searchParams.get('mod_id') || 'preview-mod';
            return jsonRes(200, {
              mod_id: modId,
              project_id: 'preview-project',
              versions: [
                {
                  id: 'ver_preview_latest',
                  version_number: '2.1.0',
                  name: '2.1.0',
                  changelog: 'Preview fixture update.',
                  date_published: '2026-07-01T12:00:00Z',
                  files: [{ filename: `${modId}-2.1.0.jar`, primary: true, hashes: { sha512: 'abc' } }],
                },
                {
                  id: 'ver_preview_prev',
                  version_number: '2.0.6',
                  name: '2.0.6',
                  date_published: '2026-05-01T12:00:00Z',
                  files: [{ filename: `${modId}-2.0.6.jar`, primary: true, hashes: { sha512: 'def' } }],
                },
              ],
            });
          }

          if (method === 'GET' && pathOnly === '/api/mods/mutate/backups') {
            return jsonRes(200, { backups: [] });
          }

          if (method === 'GET' && pathOnly.startsWith('/api/mods/mutate/jobs/')) {
            const jobId = pathOnly.slice('/api/mods/mutate/jobs/'.length);
            const job = mutateJobs(session).get(jobId);
            if (!job) return jsonRes(404, { error: 'not_found', message: 'No mutate job with that id' });
            return jsonRes(200, job);
          }

          if (
            method === 'POST' &&
            [
              '/api/mods/mutate/swap',
              '/api/mods/mutate/batch',
              '/api/mods/mutate/install',
              '/api/mods/mutate/quarantine',
              '/api/mods/mutate/undo',
            ].includes(pathOnly)
          ) {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<
              string,
              unknown
            >;
            if (body.confirm !== true) {
              return jsonRes(400, { error: 'confirm_required', message: 'Set confirm:true after reviewing the change' });
            }
            const kind =
              pathOnly.endsWith('/swap')
                ? 'swap'
                : pathOnly.endsWith('/batch')
                  ? 'batch_swap'
                  : pathOnly.endsWith('/install')
                    ? 'install'
                    : pathOnly.endsWith('/quarantine')
                      ? 'quarantine'
                      : 'undo';
            const job = beginPreviewMutateJob(session, kind, {
              mod_id: typeof body.mod_id === 'string' ? body.mod_id : undefined,
              version_id:
                typeof body.modrinth_version_id === 'string'
                  ? body.modrinth_version_id
                  : typeof body.version_id === 'string'
                    ? body.version_id
                    : undefined,
            });
            return jsonRes(202, { ok: true, job_id: job.id, state: job.state, job });
          }

          if (method === 'POST' && pathOnly === '/api/mods/disable') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<
              string,
              unknown
            >;
            const jar = String(body.jar ?? '');
            if (!jar.trim()) {
              return jsonRes(400, { ok: false, error: 'jar required' });
            }
            const { jar_before, jar_after } = setModJarOverride(session, jar, true);
            return jsonRes(200, {
              ok: true,
              preview: true,
              jar_before,
              jar_after,
            });
          }

          if (method === 'POST' && pathOnly === '/api/mods/enable') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<
              string,
              unknown
            >;
            const jar = String(body.jar ?? '');
            if (!jar.trim()) {
              return jsonRes(400, { ok: false, error: 'jar required' });
            }
            const { jar_before, jar_after } = setModJarOverride(session, jar, false);
            return jsonRes(200, {
              ok: true,
              preview: true,
              jar_before,
              jar_after,
            });
          }

          if (pathOnly === '/api/mods/configs') {
            const store = loadModConfigStore(session);
            if (method === 'GET') {
              const pathParam = new URL(url, 'http://127.0.0.1').searchParams.get('path');
              if (pathParam) {
                const entry = store[pathParam];
                if (!entry) {
                  return jsonRes(404, { ok: false, error: 'not_found', message: `not found: ${pathParam}` });
                }
                return jsonRes(200, modConfigReadPayload(pathParam, entry));
              }
              return jsonRes(200, modConfigListPayload(store));
            }
            if (method === 'PUT') {
              const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<
                string,
                unknown
              >;
              const pathKey = String(body.path ?? '').trim();
              if (!pathKey.startsWith('config/')) {
                return jsonRes(400, { ok: false, error: 'bad_path', message: 'path must be under config/' });
              }
              if (!('expected_mtime' in body)) {
                return jsonRes(400, { ok: false, error: 'expected_mtime required' });
              }
              let content: string;
              if (Array.isArray(body.fields)) {
                try {
                  const existing = store[pathKey]?.content ?? '';
                  content = applyTomlValues(existing, body.fields as TomlFormField[]);
                } catch (e) {
                  return jsonRes(400, {
                    ok: false,
                    error: 'bad_fields',
                    message: e instanceof Error ? e.message : 'invalid fields',
                  });
                }
              } else if ('content' in body) {
                content = String(body.content ?? '');
              } else {
                return jsonRes(400, { ok: false, error: 'content or fields required' });
              }
              const expected = Number(body.expected_mtime);
              const existing = store[pathKey];
              if (existing && existing.mtime !== expected) {
                return jsonRes(409, {
                  ok: false,
                  error: 'mtime_conflict',
                  message: `mtime mismatch: expected ${expected} got ${existing.mtime}`,
                });
              }
              if (Buffer.byteLength(content, 'utf8') > 512 * 1024) {
                return jsonRes(413, { ok: false, error: 'oversize', message: 'content exceeds 512 KiB' });
              }
              let backupPath: string | undefined;
              if (existing) {
                const backups = existing.backups ? [...existing.backups] : [];
                backups.push(existing.content);
                while (backups.length > 10) backups.shift();
                existing.backups = backups;
                backupPath = `watchtower/config-backups/${pathKey.replaceAll('/', '__')}/preview.bak`;
              }
              const nextMtime = Math.floor(Date.now() / 1000);
              store[pathKey] = {
                content,
                mtime: nextMtime,
                backups: existing?.backups ?? [],
              };
              session.modConfigs = store;
              return jsonRes(200, {
                path: pathKey,
                mtime: nextMtime,
                size: Buffer.byteLength(content, 'utf8'),
                ...(backupPath ? { backup_path: backupPath } : {}),
              });
            }
            return jsonRes(405, { error: 'Method not allowed' });
          }

          if (method === 'POST' && pathOnly === '/api/mods/configs/undo') {
            const store = loadModConfigStore(session);
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<
              string,
              unknown
            >;
            const pathKey = String(body.path ?? '').trim();
            const entry = store[pathKey];
            if (!entry || !(entry.backups?.length)) {
              return jsonRes(404, { ok: false, error: 'no_backup', message: `no backup for ${pathKey}` });
            }
            const prior = entry.backups[entry.backups.length - 1]!;
            entry.backups = entry.backups.slice(0, -1);
            entry.content = prior;
            entry.mtime = Math.floor(Date.now() / 1000);
            store[pathKey] = entry;
            session.modConfigs = store;
            return jsonRes(200, {
              path: pathKey,
              mtime: entry.mtime,
              size: Buffer.byteLength(entry.content, 'utf8'),
              restored_from: 'preview-backup',
            });
          }

          if (method === 'POST' && pathOnly === '/api/modrinth/scan') {
            if (getPreviewModsDir()) {
              const job = await startPreviewModrinthJob(session);
              return jsonRes(200, {
                ok: true,
                preview: true,
                preview_mods_dir: true,
                running: true,
                stage: job.stage,
                stage_label: job.stage_label,
                stage_detail: job.stage_detail,
                progress: job.progress,
              });
            }
            session.modrinth = {
              running: true,
              success: null,
              stage: 'hash',
              poll: 0,
              progress: { done: 0, total: 40 },
            };
            return jsonRes(200, {
              ok: true,
              preview: true,
              running: true,
              stage: 'hash',
              stage_label: 'Hashing jars',
              stage_detail: 'Starting scan…',
              progress: { done: 0, total: 40 },
            });
          }

          if (method === 'GET' && pathOnly === '/api/modrinth/status') {
            const liveJob = previewModrinthJobs.get(session);
            if (liveJob) {
              return jsonRes(200, {
                enabled: true,
                running: liveJob.running,
                success: liveJob.success,
                stage: liveJob.stage,
                stage_label: liveJob.stage_label,
                stage_detail: liveJob.stage_detail,
                progress: liveJob.progress,
                ...(liveJob.stats ? { stats: liveJob.stats } : {}),
                ...(liveJob.error ? { error: liveJob.error } : {}),
                preview: true,
                preview_mods_dir: true,
              });
            }
            const m = asRecord(session.modrinth);
            if (!m.running && m.success == null) {
              return jsonRes(200, readJson('modrinth-status.json') ?? { enabled: true, running: false });
            }
            const poll = Number(m.poll || 0) + 1;
            m.poll = poll;
            const total = 40;
            const done = Math.min(total, poll * 5);
            m.progress = { done, total };
            if (done < total) {
              m.stage = done < 20 ? 'hash' : 'lookup';
              session.modrinth = m;
              return jsonRes(200, {
                enabled: true,
                running: true,
                success: null,
                stage: m.stage,
                stage_label: done < 20 ? 'Hashing jars' : 'Looking up Modrinth',
                stage_detail: `Processed ${done}/${total} jars…`,
                progress: { done, total },
                preview: true,
              });
            }
            session.modrinth = { running: false, success: true, stage: 'done' };
            return jsonRes(200, {
              enabled: true,
              running: false,
              success: true,
              stage: 'done',
              stage_label: 'Done',
              progress: { done: total, total },
              stats: { matched: 28, jars_considered: 40, coverage_pct: 70 },
              preview: true,
            });
          }

          if (method === 'POST' && pathOnly === '/api/crashes/scan') {
            syncOpsCrashesFromAcks(session);
            const grouped = buildGrouped(session);
            return jsonRes(200, {
              ok: true,
              preview: true,
              ...grouped,
              scanned_at: new Date().toISOString(),
            });
          }

          if (method === 'GET' && pathOnly === '/api/crashes/context') {
            const u = new URL(url, 'http://127.0.0.1');
            const file = u.searchParams.get('file') || '';
            const bare = bareFile(file);
            const contexts = asRecord(readJson('crash-contexts.json'));
            const ctx =
              contexts[file] ||
              contexts[bare] ||
              contexts[`crash-reports/${bare}`] ||
              contexts.pre_crash ||
              null;
            return jsonRes(200, { pre_crash: ctx });
          }

          if (method === 'GET' && pathOnly === '/api/crashes/report') {
            const u = new URL(url, 'http://127.0.0.1');
            const file = u.searchParams.get('file') || '';
            const bare = bareFile(file);
            const candidates = [
              join(DATA, 'crash-reports', bare),
              join(DATA, 'crash-reports', file),
              join(DATA, 'crash-reports', `${bare}.txt`),
            ];
            for (const candidate of candidates) {
              if (existsSync(candidate)) {
                const text = readFileSync(candidate, 'utf8');
                return jsonRes(200, {
                  file: bare,
                  content: text.slice(0, 80_000),
                  truncated: text.length > 80_000,
                });
              }
            }
            return jsonRes(200, {
              file: bare,
              content: `(Crash report preview not available)\n\nFile: ${bare}`,
              truncated: false,
              missing: true,
            });
          }

          if (method === 'POST' && pathOnly === '/api/mods/forensics/find-class') {
            const fixture = asRecord(readJson('forensics-find-class.json'));
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            return jsonRes(200, {
              ...fixture,
              query: body.class || body.query || fixture.query || '',
            });
          }

          if (method === 'POST' && pathOnly === '/api/auth/login') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const username = String(body.username || '').trim();
            const password = String(body.password || '');
            const okUser = username.toLowerCase() === 'watchtower' || username.toLowerCase() === 'ella';
            if (!okUser || password !== 'password') {
              return jsonRes(401, { error: 'invalid_credentials', message: 'Invalid username or password' });
            }
            session.signedIn = true;
            const role = previewRoleFromUrl(url);
            return jsonRes(200, {
              ok: true,
              authenticated: true,
              fully_authenticated: true,
              username,
              role,
              must_change_password: false,
              totp_required: false,
              preview: true,
            });
          }

          if (method === 'POST' && pathOnly === '/api/auth/logout') {
            session.signedIn = false;
            return jsonRes(200, { ok: true });
          }

          if (method === 'GET' && pathOnly === '/api/auth/session') {
            if (!session.signedIn) {
              return jsonRes(200, { authenticated: false, auth_required: true });
            }
            const role = previewRoleFromUrl(url);
            const username = role === 'owner' ? 'ella' : role === 'admin' ? 'marco' : 'sam';
            const appearance =
              session.appearance && typeof session.appearance === 'object'
                ? (session.appearance as Record<string, unknown>)
                : {};
            const accounts = seedAccounts(session);
            const me = accounts.find((a) => String(a.username).toLowerCase() === username) ?? null;
            const linkedUuid =
              typeof me?.minecraft_uuid === 'string' && me.minecraft_uuid.trim()
                ? String(me.minecraft_uuid).trim()
                : null;
            const linkedName =
              typeof me?.minecraft_name === 'string' && me.minecraft_name.trim()
                ? String(me.minecraft_name).trim()
                : null;
            const caps = previewCapabilities(role, url, me);
            return jsonRes(200, {
              authenticated: true,
              fully_authenticated: true,
              username,
              preview: true,
              must_change_password: false,
              role,
              can_write: role === 'owner' || role === 'admin',
              capabilities: caps.capabilities,
              can_mutate_mods: caps.can_mutate_mods,
              can_disable_mods: caps.can_disable_mods,
              can_edit_configs: caps.can_edit_configs,
              can_review_crashes: caps.can_review_crashes,
              can_compose_support: caps.can_compose_support,
              ...(linkedUuid
                ? { minecraft_uuid: linkedUuid, minecraft_name: linkedName || username }
                : {}),
              ...(typeof appearance.ui_theme === 'string' ? { ui_theme: appearance.ui_theme } : {}),
              ...(typeof appearance.ui_accent === 'string' ? { ui_accent: appearance.ui_accent } : {}),
            });
          }

          if (method === 'PUT' && pathOnly === '/api/accounts/me/appearance') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<
              string,
              unknown
            >;
            const theme = String(body.theme ?? '').trim().toLowerCase();
            const accent = String(body.accent ?? '').trim().toLowerCase();
            const themes = new Set(['light', 'dark', 'black', 'system']);
            const accents = new Set([
              'signal',
              'amber',
              'teal',
              'violet',
              'rose',
              'green',
              'coral',
              'slate',
            ]);
            if (!themes.has(theme) || !accents.has(accent)) {
              return jsonRes(400, {
                ok: false,
                error: 'invalid_appearance',
                message: 'invalid theme or accent',
              });
            }
            session.appearance = { ui_theme: theme, ui_accent: accent };
            return jsonRes(200, { ok: true, ui_theme: theme, ui_accent: accent });
          }

          if (method === 'GET' && pathOnly === '/api/accounts') {
            return jsonRes(200, { accounts: seedAccounts(session) });
          }

          if (method === 'POST' && pathOnly === '/api/accounts') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const username = String(body.username || '').trim();
            const role = String(body.role || 'viewer').trim().toLowerCase();
            const accounts = seedAccounts(session);
            if (!validUsername(username)) {
              return jsonRes(400, {
                error: 'invalid_account',
                message: 'Username must be 3–32 characters (letters, numbers, _ or -)',
              });
            }
            if (!['owner', 'admin', 'viewer'].includes(role)) {
              return jsonRes(400, { error: 'invalid_account', message: 'Unknown role' });
            }
            if (
              accounts.some((a) => String(a.username).toLowerCase() === username.toLowerCase())
            ) {
              return jsonRes(400, {
                error: 'invalid_account',
                message: 'Username already exists',
              });
            }
            const created = {
              id: `acc_${Math.random().toString(36).slice(2, 10)}`,
              username,
              role,
              disabled: false,
              totp_enabled: false,
              created_at: new Date().toISOString(),
              last_login_at: null,
              is_you: false,
            };
            accounts.push(created);
            session.accounts = accounts;
            return jsonRes(200, { ok: true, ...created, temp_password: 'Preview-Temp-1234' });
          }

          if (method === 'POST' && pathOnly === '/api/accounts/update') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const id = String(body.id || '');
            const accounts = seedAccounts(session);
            const idx = accounts.findIndex((a) => String(a.id) === id);
            if (idx < 0) {
              return jsonRes(400, { error: 'invalid_account', message: 'Unknown account' });
            }
            let row = { ...accounts[idx]! };
            if (body.role !== undefined) {
              const role = String(body.role).trim().toLowerCase();
              if (!['owner', 'admin', 'viewer'].includes(role)) {
                return jsonRes(400, { error: 'invalid_account', message: 'Unknown role' });
              }
              if (
                String(row.role) === 'owner' &&
                role !== 'owner' &&
                !row.disabled &&
                ownerCount(accounts) <= 1
              ) {
                return jsonRes(409, {
                  error: 'last_owner',
                  message: 'Cannot demote the last owner',
                });
              }
              row.role = role;
            }
            if (body.disabled !== undefined) {
              const disabled = Boolean(body.disabled);
              if (
                disabled &&
                String(row.role) === 'owner' &&
                !row.disabled &&
                ownerCount(accounts) <= 1
              ) {
                return jsonRes(409, {
                  error: 'last_owner',
                  message: 'Cannot disable the last owner',
                });
              }
              row.disabled = disabled;
            }
            if (body.clear_minecraft === true || body.minecraft_uuid === '') {
              delete row.minecraft_uuid;
              delete row.minecraft_name;
            } else if (typeof body.minecraft_uuid === 'string' && body.minecraft_uuid.trim()) {
              row.minecraft_uuid = String(body.minecraft_uuid).trim();
              row.minecraft_name = String(body.minecraft_name || '').trim() || 'Player';
            }
            
            if (accountCapabilityPatchTouched(body)) {
              const onlyCapabilities =
                body.capabilities !== undefined &&
                PREVIEW_ACCOUNT_CAPS.every(({ patchKey }) => body[patchKey] === undefined);
              if (onlyCapabilities && Array.isArray(body.capabilities)) {
                row.capabilities = Array.from(
                  new Set(
                    body.capabilities.filter((c): c is string => typeof c === 'string'),
                  ),
                );
              } else {
                let next = Array.isArray(row.capabilities)
                  ? (row.capabilities as string[]).filter((c): c is string => typeof c === 'string')
                  : [];
                for (const { patchKey, capId, rowFlag } of PREVIEW_ACCOUNT_CAPS) {
                  if (body[patchKey] === undefined) continue;
                  row[rowFlag] = body[patchKey] === true;
                  next = next.filter((c) => c !== capId);
                  if (body[patchKey] === true) next.push(capId);
                }
                row.capabilities = Array.from(new Set(next));
              }
              if (onlyCapabilities && Array.isArray(row.capabilities)) {
                const capList = row.capabilities as string[];
                if (String(row.role) !== 'owner') {
                  for (const { rowFlag, capId } of PREVIEW_ACCOUNT_CAPS) {
                    row[rowFlag] = capList.includes(capId);
                  }
                }
              }
              accounts[idx] = syncAccountCapabilityFlags(row);
              row = accounts[idx];
            }
            accounts[idx] = row;
            session.accounts = accounts;
            const out: Record<string, unknown> = { ok: true };
            if (row.minecraft_uuid) {
              out.minecraft_uuid = row.minecraft_uuid;
              out.minecraft_name = row.minecraft_name || 'Player';
            } else {
              out.clear_minecraft = true;
            }
            return jsonRes(200, out);
          }

          if (method === 'POST' && pathOnly === '/api/accounts/me/minecraft') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const role = previewRoleFromUrl(url);
            const username = role === 'owner' ? 'ella' : role === 'admin' ? 'marco' : 'sam';
            const accounts = seedAccounts(session);
            const idx = accounts.findIndex((a) => String(a.username).toLowerCase() === username);
            if (idx < 0) {
              return jsonRes(400, { error: 'invalid_account', message: 'Unknown account' });
            }
            const row = { ...accounts[idx]! };
            if (body.clear === true) {
              delete row.minecraft_uuid;
              delete row.minecraft_name;
              accounts[idx] = row;
              session.accounts = accounts;
              return jsonRes(200, { ok: true, clear: true });
            }
            const uuid = String(body.uuid || '').trim();
            const name = String(body.name || username).trim() || username;
            if (!uuid) {
              return jsonRes(400, {
                error: 'invalid_minecraft_link',
                message: 'Minecraft UUID is required',
              });
            }
            row.minecraft_uuid = uuid;
            row.minecraft_name = name;
            accounts[idx] = row;
            session.accounts = accounts;
            return jsonRes(200, {
              ok: true,
              minecraft_uuid: uuid,
              minecraft_name: name,
            });
          }

          if (method === 'POST' && pathOnly === '/api/accounts/reset-password') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const id = String(body.id || '');
            const accounts = seedAccounts(session);
            const idx = accounts.findIndex((a) => String(a.id) === id);
            if (idx < 0) {
              return jsonRes(400, { error: 'invalid_account', message: 'Unknown account' });
            }
            if (body.clear_2fa) {
              accounts[idx] = { ...accounts[idx]!, totp_enabled: false };
              session.accounts = accounts;
            }
            return jsonRes(200, { ok: true, temp_password: 'Preview-Reset-5678' });
          }

          if (method === 'POST' && pathOnly === '/api/accounts/delete') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const id = String(body.id || '');
            const accounts = seedAccounts(session);
            const idx = accounts.findIndex((a) => String(a.id) === id);
            if (idx < 0) {
              return jsonRes(400, { error: 'invalid_account', message: 'Unknown account' });
            }
            const row = accounts[idx]!;
            if (row.is_you) {
              return jsonRes(400, {
                error: 'cannot_delete_self',
                message: 'You cannot delete your own account',
              });
            }
            if (String(row.role) === 'owner' && !row.disabled && ownerCount(accounts) <= 1) {
              return jsonRes(409, {
                error: 'last_owner',
                message: 'Cannot delete the last owner',
              });
            }
            accounts.splice(idx, 1);
            session.accounts = accounts;
            return jsonRes(200, { ok: true });
          }

          if (method === 'GET' && pathOnly === '/api/audit-log') {
            const u = new URL(url, 'http://127.0.0.1');
            const limitRaw = Number(u.searchParams.get('limit') || 200);
            const limit = Number.isFinite(limitRaw)
              ? Math.max(1, Math.min(2000, Math.floor(limitRaw)))
              : 200;
            const file = asRecord(readJson('audit-log.json'));
            const entries = asArray(file.entries);
            const truncated = entries.length > limit || Boolean(file.truncated);
            const retention =
              typeof file.retention_days === 'number' ? file.retention_days : 90;
            const maxEntries =
              typeof file.max_entries === 'number' ? file.max_entries : 2000;
            return jsonRes(200, {
              entries: entries.slice(0, limit),
              truncated,
              retention_days: retention,
              max_entries: maxEntries,
            });
          }

          if (method === 'GET' && pathOnly === '/api/settings') {
            return jsonRes(200, settingsGetPayload(session));
          }

          if (method === 'POST' && pathOnly === '/api/settings') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const base = (session.settings as Record<string, unknown>)
              ?? (readJson('preview-settings.json') as Record<string, unknown>)
              ?? {};
            // Accept camelCase writes from the live API contract; store snake_case for GET.
            const next = { ...base };
            if (body.checks && typeof body.checks === 'object' && !Array.isArray(body.checks)) {
              const current = normalizeDetectorChecks(next.checks);
              next.checks = applyDetectorCheckUpdates(
                current,
                body.checks as Record<string, unknown>,
              );
            }
            const camelToSnake: Record<string, string> = {
              lookbackHours: 'lookback_hours',
              incremental: 'incremental',
              updateCheck: 'update_check',
              metricsContextBanner: 'metrics_context_banner',
              cpuDisplay: 'cpu_display',
              tpsWarn: 'tps_warn',
              msptWarn: 'mspt_warn',
              opsPollSec: 'ops_poll_sec',
              opsLogScanSec: 'ops_log_scan_sec',
              modrinthLookup: 'modrinth_lookup',
              modrinthAutoScanOnModChanges: 'modrinth_auto_scan_on_mod_changes',
              sparkEnabled: 'spark_enabled',
              sparkAutoCaptureOnLag: 'spark_auto_capture_on_lag',
              sparkAutoCaptureWindowSec: 'spark_auto_capture_window_sec',
              sparkAutoCaptureCooldownSec: 'spark_auto_capture_cooldown_sec',
              baselineAutoCapture: 'baseline_auto_capture',
              baselineRegressionThresholdPct: 'baseline_regression_threshold_pct',
              diskWarnPct: 'disk_warn_pct',
              diskFillWarnDays: 'disk_fill_warn_days',
              diskIoLatencyWarnMs: 'disk_io_latency_warn_ms',
              chunkWritePressureEnabled: 'chunk_write_pressure_enabled',
              chunkWriteGrowthChunks: 'chunk_write_growth_chunks',
              chunkWriteSustainedScans: 'chunk_write_sustained_scans',
              backupStaleHours: 'backup_stale_hours',
              reportRetentionDays: 'report_retention_days',
              reportRetentionCount: 'report_retention_count',
            };
            for (const [k, v] of Object.entries(body)) {
              if (k === 'checks') continue;
              const snake = camelToSnake[k] ?? k;
              next[snake] = v;
            }
            session.settings = next;
            return jsonRes(200, { ok: true, settings: settingsGetPayload(session) });
          }

          if (method === 'GET' && pathOnly === '/api/samples') {
            const u = new URL(url, 'http://127.0.0.1');
            const minutes = Number(u.searchParams.get('minutes') || 60);
            const maxPoints = Number(u.searchParams.get('max_points') || 500);
            const full = readLiveSamples() ?? {};
            return jsonRes(200, sliceSamplesPayload(full, minutes, maxPoints));
          }

          if (method === 'GET' && pathOnly === '/api/players') {
            const facts = (readJson('facts.json') as Record<string, unknown> | null) ?? {};
            const ops = (readJson('ops-cache.json') as Record<string, unknown> | null) ?? {};
            const live = (readJson('live-envelope.json') as Record<string, unknown> | null) ?? {};
            const optional = (facts.optional as Record<string, unknown> | undefined) ?? {};
            const fromOps = ops.player_directory;
            const fromFacts = optional.player_directory;
            const directory =
              fromOps && typeof fromOps === 'object'
                ? structuredClone(fromOps)
                : fromFacts && typeof fromFacts === 'object'
                  ? structuredClone(fromFacts)
                  : null;
            if (directory && typeof directory === 'object' && !Array.isArray(directory)) {
              const dir = directory as Record<string, unknown>;
              const latest = (live.latest as Record<string, unknown> | undefined) ?? {};
              if (latest.players_online != null && dir.online_count == null) {
                dir.online_count = latest.players_online;
              }
              if (!dir.scanned_at) {
                dir.scanned_at = new Date().toISOString();
              }
            }
            return jsonRes(200, { player_directory: directory });
          }

          if (method === 'GET' && pathOnly === '/api/config-audit') {
            const dedicated = readJson('config-audit.json');
            if (dedicated && typeof dedicated === 'object') {
              return jsonRes(200, dedicated);
            }
            const facts = (readJson('facts.json') as Record<string, unknown> | null) ?? {};
            const optional = (facts.optional as Record<string, unknown> | undefined) ?? {};
            const audit = optional.config_launch_audit;
            if (audit && typeof audit === 'object') {
              return jsonRes(200, audit);
            }
            return jsonRes(200, {
              status: 'unavailable',
              detail: 'No config launch audit in fixtures',
              properties: [],
            });
          }

          if (pathOnly === '/api/weekly-digest') {
            const ops = (readJson('ops-cache.json') as Record<string, unknown> | null) ?? {};
            const block = (ops.weekly_digest as Record<string, unknown> | undefined) ?? { history: [] };
            if (method === 'GET') {
              return jsonRes(200, block);
            }
            if (method === 'POST') {
              const history = Array.isArray(block.history) ? block.history : [];
              const digest = history[0] ?? null;
              return jsonRes(200, { ok: true, digest });
            }
          }

          if (method === 'GET' && pathOnly === '/api/soft-hang/dump') {
            const u = new URL(url, 'http://127.0.0.1');
            const file = u.searchParams.get('file') || 'hang-preview.txt';
            const content = [
              'WatchTower hang dump',
              'phase=ticking',
              'stall_seconds=48',
              'captured_at=2026-08-02T00:00:45Z',
              '',
              '"Server thread" #29 prio=5 Id=29 RUNNABLE',
              '  at net.minecraft.server.MinecraftServer.tickServer(MinecraftServer.java:0)',
              '  at net.minecraft.server.MinecraftServer.runServer(MinecraftServer.java:0)',
              '  ... fixture preview stacks ...',
              '',
              '"watchtower-soft-hang" #88 prio=5 Id=88 TIMED_WAITING',
              '  at java.base@21/java.lang.Thread.sleep(Native Method)',
            ].join('\n');
            return jsonRes(200, {
              ok: true,
              file,
              path: `watchtower/hangs/${file}`,
              content,
              truncated: false,
              size: content.length,
              preview: true,
            });
          }

          if (method === 'GET' && pathOnly === '/api/logs/content') {
            const u = new URL(url, 'http://127.0.0.1');
            const file = u.searchParams.get('file') || '';
            const tail = Math.max(50, Math.min(10_000, Number(u.searchParams.get('tail') || 2000)));
            const name = file.replace(/\.gz$/i, '');
            const candidates = [
              join(DATA, 'logs', file),
              join(DATA, 'logs', `${name}.txt`),
              join(DATA, 'logs', name),
              join(DATA, 'logs', `${name}.log.txt`),
            ];
            let text: string | null = null;
            for (const candidate of candidates) {
              if (existsSync(candidate)) {
                text = readFileSync(candidate, 'utf8');
                break;
              }
            }
            if (text == null) {
              return jsonRes(404, { error: 'log_missing', file });
            }
            const lines = text.split(/\r?\n/);
            const sliced = lines.slice(Math.max(0, lines.length - tail));
            return jsonRes(200, {
              file,
              tail,
              content: sliced.join('\n'),
              truncated: lines.length > tail,
              line_count: sliced.length,
            });
          }

          if (method === 'GET' && pathOnly.startsWith('/api/performance/dashboard')) {
            const q = new URL(url, 'http://127.0.0.1').searchParams.get('window') || '7d';
            const file = q === '30d' ? 'performance-dashboard-30d.json' : 'performance-dashboard.json';
            const data = (readJson(file) as Record<string, unknown> | null) ?? {};
            if (session.baselineRegression) {
              return jsonRes(200, {
                ...data,
                baseline_regression: session.baselineRegression,
              });
            }
            return jsonRes(200, data);
          }

          if (method === 'POST' && pathOnly === '/api/performance/baseline') {
            session.baselineRegression = {
              active: false,
              has_baseline: true,
              can_set_baseline: true,
              baseline_source: 'manual',
              severity: 'ok',
              label: 'On pace with baseline',
              detail:
                'Last 7 days are within threshold of your saved baseline (preview — baseline reset locally).',
              baseline_captured_at: new Date().toISOString(),
              threshold_pct: 10,
            };
            return jsonRes(200, {
              ok: true,
              preview: true,
              baseline_regression: session.baselineRegression,
            });
          }

          if (method === 'GET' && pathOnly.startsWith('/api/performance/export')) {
            const q = new URL(url, 'http://127.0.0.1').searchParams.get('window') || '7d';
            void q;
            return {
              status: 200,
              contentType: 'text/csv; charset=utf-8',
              body: [
                'date,mspt_avg,mspt_p95,tps_avg,players_peak,low_tps_minutes',
                '2026-07-16,8.9,21,20,7,0',
                '2026-07-17,9.2,24,19.9,6,2',
                '# preview stub — full export available against a live Watchtower server',
              ].join('\n'),
            };
          }

          if (method === 'GET' && pathOnly.startsWith('/api/performance/insights')) {
            const q = new URL(url, 'http://127.0.0.1').searchParams.get('window') || '7d';
            const file = q === '30d' ? 'performance-insights-30d.json' : 'performance-insights.json';
            return jsonRes(200, readJson(file) ?? {});
          }

          if (method === 'GET' && pathOnly.startsWith('/api/performance/rollups')) {
            const hours = new URL(url, 'http://127.0.0.1').searchParams.get('hours') || '24';
            const file =
              hours === '168' || hours === '7d'
                ? 'performance-rollups-7d.json'
                : hours === '720' || hours === '30d'
                  ? 'performance-rollups-30d.json'
                  : 'performance-rollups.json';
            return jsonRes(200, readJson(file) ?? {});
          }

          if (method === 'GET' && pathOnly === '/api/preview/profile') {
            return jsonRes(200, readJson('active-profile.json') ?? { name: 'normal' });
          }

          if (method === 'GET' && pathOnly === '/api/issues/acks') {
            return jsonRes(200, { acknowledged_issues: session.acks ?? {} });
          }

          if (method === 'POST' && pathOnly === '/api/issues/ack') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const key = String(body.id || body.key || '');
            const acks = (session.acks as Record<string, unknown>) ?? {};
            if (key) {
              const reviewed =
                typeof body.reviewed === 'boolean'
                  ? body.reviewed
                  : !(body.ack === false || body.acked === false);
              if (!reviewed) {
                delete acks[key];
              } else {
                acks[key] = { at: new Date().toISOString(), ackedAt: new Date().toISOString(), by: 'dashboard' };
              }
              session.acks = acks;
            }
            syncIssuesLiveFromAcks(session);
            return jsonRes(200, { ok: true, acknowledged_issues: session.acks ?? {} });
          }

          if (method === 'POST' && pathOnly === '/api/issues/acknowledge-all') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const ids = Array.isArray(body.ids)
              ? body.ids.map(String)
              : Array.isArray(body.keys)
                ? body.keys.map(String)
                : [];
            const acks = (session.acks as Record<string, unknown>) ?? {};
            const at = new Date().toISOString();
            for (const id of ids) {
              if (id) acks[id] = { at, ackedAt: at, by: 'dashboard', bulk: true };
            }
            session.acks = acks;
            syncIssuesLiveFromAcks(session);
            return jsonRes(200, {
              ok: true,
              acknowledged: ids.length,
              acknowledged_issues: session.acks ?? {},
            });
          }

          if (method === 'GET' && pathOnly === '/api/issues/suppressions') {
            let list = Array.isArray(session.suppressions) ? (session.suppressions as unknown[]) : [];
            if (list.length === 0) {
              const facts = readJson('facts.json') as Record<string, unknown> | null;
              const optional = (facts?.optional ?? {}) as Record<string, unknown>;
              const fromFacts = Array.isArray(optional.suppressed_issues) ? optional.suppressed_issues : [];
              list = fromFacts.map((row) => {
                const r = row as Record<string, unknown>;
                return {
                  id: String(r.id || ''),
                  message: String(r.message || r.id || ''),
                  severity: String(r.severity || 'warning'),
                  suppressed_at: new Date().toISOString(),
                  source: 'fixture',
                };
              }).filter((r) => r.id);
              session.suppressions = list;
            }
            return jsonRes(200, { suppressions: list, ids: list.map((r) => String((r as { id?: string }).id || '')) });
          }

          if (method === 'POST' && pathOnly === '/api/issues/suppress') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const id = String(body.issue_id || body.id || '');
            if (!id) return jsonRes(400, { error: 'missing_issue_id' });
            const list = Array.isArray(session.suppressions)
              ? ([...(session.suppressions as unknown[])] as Record<string, unknown>[])
              : [];
            if (!list.some((r) => String(r.id) === id)) {
              list.push({
                id,
                message: String(body.message || id),
                severity: String(body.severity || 'warning'),
                suppressed_at: new Date().toISOString(),
                source: 'ui',
              });
            }
            session.suppressions = list;
            return jsonRes(200, { ok: true, id });
          }

          if (method === 'POST' && pathOnly === '/api/issues/unsuppress') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const id = String(body.issue_id || body.id || '');
            const list = Array.isArray(session.suppressions)
              ? (session.suppressions as Record<string, unknown>[]).filter((r) => String(r.id) !== id)
              : [];
            session.suppressions = list;
            return jsonRes(200, { ok: true, id });
          }

          if (method === 'GET' && pathOnly === '/api/support/catalog') {
            return jsonRes(200, {
              bundle_version: 4,
              soft_budget_bytes: 25 * 1024 * 1024,
              hard_budget_bytes: 100 * 1024 * 1024,
              logs: [
                { name: 'latest.log', size: 120000, mtime: Date.now() / 1000, gz: false },
                { name: 'debug.log', size: 80000, mtime: Date.now() / 1000 - 3600, gz: false },
              ],
              crashes: [
                { file: 'crash-sample-server.txt', label: 'Sample crash', size: 12000 },
              ],
              spark: [],
              stores: {
                ops_cache: { present: true, size: 50000 },
                performance_rollups: { present: true, size: 20000 },
                watchtower_conf: { present: true, size: 2000 },
              },
              preview: true,
            });
          }

          if (method === 'POST' && pathOnly === '/api/support/quality-gate') {
            return jsonRes(200, {
              ok: true,
              override_allowed: true,
              preview: true,
              summary: { pass: 5, warn: 1, skip: 1 },
              checks: [
                {
                  id: 'log_present',
                  status: 'pass',
                  message: 'Log file present for this pack.',
                  required: false,
                },
                {
                  id: 'mod_list',
                  status: 'pass',
                  message: 'Mod list found in ops snapshot.',
                  required: false,
                },
                {
                  id: 'java_loader',
                  status: 'pass',
                  message: 'Java and loader recorded for this pack.',
                  required: false,
                },
                {
                  id: 'secrets_redacted',
                  status: 'pass',
                  message: 'Secrets, IPs, and UUIDs are stripped when the zip is built.',
                  required: false,
                },
                {
                  id: 'crash_if_relevant',
                  status: 'warn',
                  message:
                    'This pack type usually needs a crash report — pick one if the incident crashed.',
                  required: false,
                },
                {
                  id: 'incident_window',
                  status: 'skip',
                  message: 'No crash selected — skip log coverage check.',
                  required: false,
                },
                {
                  id: 'hang_dump',
                  status: 'skip',
                  message: 'Hang dumps come in a later WatchTower update.',
                  required: false,
                },
              ],
            });
          }

          if (method === 'POST' && pathOnly === '/api/support/compose') {
            session.supportZipReady = true;
            return jsonRes(200, {
              ok: true,
              preview: true,
              message: 'Support compose simulated (no zip in fixture preview)',
              job_id: `preview-${Date.now()}`,
            });
          }

          if (method === 'GET' && pathOnly === '/api/support/bundle') {
            const emptyZip = Buffer.from([
              0x50, 0x4b, 0x05, 0x06, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
              0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            ]);
            return {
              status: 200,
              contentType: 'application/zip',
              body: emptyZip,
            };
          }

          if (method === 'GET' && pathOnly === '/api/reports/status') {
            return jsonRes(200, {
              running: false,
              success: true,
              zip_ready: Boolean(session.supportZipReady),
              message: 'preview',
              preview: true,
            });
          }

          if (method === 'POST' && pathOnly === '/api/onboarding/discovery/start') {
            session.discovery = {
              running: true,
              success: null,
              stage: 'window',
              poll: 0,
              started_at: new Date().toISOString(),
              counts: { logs: 0, crashes: 0, jars: 0, active_issues: 0 },
            };
            return jsonRes(200, { ok: true, preview: true });
          }

          if (method === 'GET' && pathOnly === '/api/onboarding/discovery/status') {
            const d = asRecord(session.discovery);
            if (!d.running && d.success == null) {
              return jsonRes(200, { running: false, success: null, stage: null, preview: true });
            }
            const stages = ['window', 'collect', 'analyze', 'enrich', 'write', 'finalize', 'done'];
            const poll = Number(d.poll || 0) + 1;
            d.poll = poll;
            // Linger on collect for several polls so progress/counts are visible
            let stage = String(d.stage || 'window');
            let stageIdx = stages.indexOf(stage);
            if (d.running) {
              if (stage === 'collect' && poll < 8) {
                // stay on collect
              } else if (stageIdx >= 0 && stageIdx < stages.length - 1 && (stage !== 'collect' || poll >= 8)) {
                stage = stages[stageIdx + 1]!;
                stageIdx = stages.indexOf(stage);
                d.stage = stage;
                if (stage !== 'collect') d.poll = 0;
              }
            }

            const counts = asRecord(d.counts);
            if (stage === 'collect' || stageIdx >= 1) {
              counts.logs = Math.min(48, Math.max(Number(counts.logs) || 0, Math.floor(poll * 6)));
              counts.crashes = Math.min(4, Math.max(Number(counts.crashes) || 0, Math.floor(poll / 2)));
              counts.jars = Math.min(120, Math.max(Number(counts.jars) || 0, Math.floor(poll * 14)));
            }
            if (stageIdx >= 3) counts.active_issues = 3;
            d.counts = counts;

            const started = Date.parse(String(d.started_at || Date.now()));
            const elapsed_ms = Math.max(0, Date.now() - (Number.isFinite(started) ? started : Date.now()));

            if (d.running && stage !== 'done') {
              const batchTotal = stage === 'collect' ? 48 : stages.length;
              const batchDone =
                stage === 'collect' ? Math.min(48, Math.max(1, Number(counts.logs) || poll)) : Math.max(1, stageIdx + 1);
              session.discovery = d;
              return jsonRes(200, {
                running: true,
                success: null,
                stage,
                stage_label:
                  stage === 'collect'
                    ? 'Collecting logs, crashes, mods, host metrics'
                    : stage === 'analyze'
                      ? 'Analyzing health and crashes'
                      : stage === 'enrich'
                        ? 'Enriching incidents and scorecard'
                        : stage === 'write'
                          ? 'Writing facts and brief'
                          : stage === 'finalize'
                            ? 'Saving state and ops cache'
                            : 'Computing time window',
                stage_detail:
                  stage === 'collect'
                    ? `Scanning log ${batchDone}/${batchTotal}…`
                    : stage === 'analyze'
                      ? 'Scoring crashes and health windows…'
                      : 'Working…',
                progress: { done: batchDone, total: batchTotal },
                counts,
                elapsed_ms,
                preview: true,
              });
            }

            session.discovery = {
              running: false,
              success: true,
              stage: 'done',
              counts: { logs: 48, crashes: 4, jars: 120, active_issues: 3 },
            };
            return jsonRes(200, {
              running: false,
              success: true,
              stage: 'done',
              stage_label: 'Done',
              progress: { done: 7, total: 7 },
              counts: { logs: 48, crashes: 4, jars: 120, active_issues: 3 },
              elapsed_ms,
              preview: true,
            });
          }

          if (method === 'GET' && pathOnly === '/api/fs/roots') {
            return jsonRes(200, {
              roots: [
                { path: '/srv/minecraft/backups', label: 'Server backups (preview)', archive_count: 3 },
                { path: '/srv/minecraft', label: 'Server directory (preview)', archive_count: 0 },
              ],
              preview: true,
            });
          }

          if (method === 'GET' && pathOnly === '/api/fs/list') {
            const q = new URL(url, 'http://127.0.0.1').searchParams.get('path') || '/srv/minecraft';
            return jsonRes(200, {
              path: q,
              breadcrumbs: [q],
              entries: [
                { name: 'world-backups', path: `${q}/world-backups`, kind: 'dir', archive_count: 2 },
                { name: 'daily', path: `${q}/daily`, kind: 'dir', archive_count: 5 },
              ],
              archive_count: 0,
              truncated: false,
              preview: true,
            });
          }

          if (method === 'POST' && pathOnly === '/api/backups/dirs') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const dirs = Array.isArray(body.dirs)
              ? (body.dirs as unknown[]).map((d) => String(d).trim()).filter(Boolean)
              : [];
            const base = (session.settings as Record<string, unknown>)
              ?? (readJson('preview-settings.json') as Record<string, unknown>)
              ?? {};
            session.settings = {
              ...base,
              backup_dirs: dirs.join(', '),
              backup_dir: dirs[0] ?? '',
              backup_tracking_enabled: true,
            };
            return jsonRes(200, {
              ok: true,
              saved_dirs: dirs,
              preview: true,
            });
          }

          if (method === 'POST' && pathOnly === '/api/backups/external') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<string, unknown>;
            const base = (session.settings as Record<string, unknown>)
              ?? (readJson('preview-settings.json') as Record<string, unknown>)
              ?? {};
            session.settings = {
              ...base,
              backup_tracking_enabled: body.trackingEnabled !== false,
              backup_tracking_mode: body.trackingMode ?? 'off',
            };
            return jsonRes(200, {
              ok: true,
              settings: session.settings,
              backup_webhook_token: body.generateWebhookToken ? 'preview-webhook-token' : undefined,
              preview: true,
            });
          }

          if (method === 'POST' && pathOnly === '/api/backups/external/test') {
            return jsonRes(200, { ok: true, backup_external: { status: 'ok', preview: true } });
          }

          if (method === 'POST' && pathOnly === '/api/backups/scan') {
            return jsonRes(200, { ok: true, preview: true });
          }

          if (method === 'POST' && pathOnly === '/api/backups/verify') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<
              string,
              unknown
            >;
            const path = String(body.path ?? '');
            const ops = asRecord(session.opsCache ?? readJson('ops-cache.json'));
            if (!session.opsCache) session.opsCache = structuredClone(ops);
            const live = asRecord(asRecord(session.opsCache).backups_live);
            const inventory = Array.isArray(live.inventory) ? (live.inventory as Record<string, unknown>[]) : [];
            for (const row of inventory) {
              if (String(row.path ?? '') === path || String(row.file ?? row.filename ?? '') === path) {
                row.verify = {
                  status: 'pending',
                  mode: 'light',
                  findings: [],
                  checked_at: new Date().toISOString(),
                };
              }
            }
            live.inventory = inventory;
            (session.opsCache as Record<string, unknown>).backups_live = live;
            // Preview: light-verify is instant on disk — pause so the UI can show scanning chrome.
            await new Promise((r) => setTimeout(r, 1100));
            const verify = {
              status: 'verified',
              mode: 'light',
              findings: ['archive_ok', 'has_level.dat', 'has_region_mca'],
              checked_at: new Date().toISOString(),
            };
            for (const row of inventory) {
              if (String(row.path ?? '') === path || String(row.file ?? row.filename ?? '') === path) {
                row.verify = { ...verify };
              }
            }
            live.inventory = inventory;
            (session.opsCache as Record<string, unknown>).backups_live = live;
            // Clear backup-verify issue when newest archive is no longer broken/suspicious.
            const newest = inventory[0];
            const newestStatus = String(asRecord(newest?.verify).status ?? '');
            if (newestStatus !== 'broken' && newestStatus !== 'suspicious') {
              const issues = asArray<Record<string, unknown>>(
                (session.opsCache as Record<string, unknown>).issues_live,
              ).filter((row) => String(row.id ?? row.key ?? '') !== 'BACKUP_VERIFY_FAILED');
              (session.opsCache as Record<string, unknown>).issues_live = issues;
            }
            return jsonRes(200, {
              ok: true,
              preview: true,
              path,
              verify,
            });
          }

          if (method === 'POST' && pathOnly === '/api/backups/test-restore') {
            const body = (requestBody && typeof requestBody === 'object' ? requestBody : {}) as Record<
              string,
              unknown
            >;
            const path = String(body.path ?? '');
            const id = `preview-${Date.now().toString(36)}`;
            session.backupTestRestore = {
              id,
              path,
              dest: `watchtower/restore-verify/${id}`,
              status: 'running',
              progress_pct: 35,
              started_at: new Date().toISOString(),
              _previewTicks: 0,
            };
            return jsonRes(200, {
              ok: true,
              preview: true,
              job: session.backupTestRestore,
            });
          }

          if (method === 'GET' && pathOnly === '/api/backups/test-restore/status') {
            const job = asRecord(session.backupTestRestore);
            if (String(job.status ?? '') === 'running') {
              const ticks = Number(job._previewTicks ?? 0) + 1;
              if (ticks >= 2) {
                session.backupTestRestore = {
                  id: job.id,
                  path: job.path,
                  dest: job.dest,
                  status: 'ok',
                  progress_pct: 100,
                  started_at: job.started_at,
                  finished_at: new Date().toISOString(),
                  verify: {
                    status: 'verified',
                    mode: 'light',
                    findings: ['archive_ok', 'has_level.dat', 'has_region_mca'],
                  },
                };
              } else {
                session.backupTestRestore = {
                  ...job,
                  _previewTicks: ticks,
                  progress_pct: ticks === 1 ? 70 : 35,
                };
              }
            }
            return jsonRes(200, {
              ok: true,
              preview: true,
              job: asRecord(session.backupTestRestore),
            });
          }

          if (method === 'POST' && pathOnly === '/api/backups/test-restore/cleanup') {
            session.backupTestRestore = {};
            return jsonRes(200, { ok: true, preview: true });
          }

          if (method === 'GET' && pathOnly === '/api/brief') {
            const briefPath = join(DATA, 'brief.txt');
            const text = existsSync(briefPath) ? readFileSync(briefPath, 'utf8') : '';
            return {
              status: 200,
              contentType: 'text/plain; charset=utf-8',
              body: text,
            };
          }

          if (method === 'GET' && map[pathOnly]) {
            const data = readJson(map[pathOnly]);
            if (data == null) return jsonRes(404, { error: 'fixture_missing', path: map[pathOnly] });
            if (pathOnly === '/api/facts' && data && typeof data === 'object') {
              applyPreviewFactsModsOverlay(data as Record<string, unknown>);
            }
            return jsonRes(200, data);
          }

          // Generic fallback: /api/foo-bar -> data/foo-bar.json
          if (method === 'GET') {
            const slug = pathOnly.replace(/^\/api\//, '').replace(/\//g, '-');
            const candidate = `${slug}.json`;
            if (existsSync(join(DATA, candidate))) {
              return jsonRes(200, readJson(candidate));
            }
          }

          return jsonRes(404, { error: 'not_found', path: pathOnly, preview: true });
        
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    return jsonRes(500, { error: 'fixture_api_error', message });
  }
}

export function listFixtureFiles(): string[] {
  if (!existsSync(DATA)) return [];
  return readdirSync(DATA)
    .filter((name) => extname(name) === '.json' || name.endsWith('.txt'))
    .filter((name) => statSync(join(DATA, name)).isFile());
}
