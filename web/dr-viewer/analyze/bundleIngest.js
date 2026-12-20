/**
 * Ingest Watchtower DR bundle zip (manifest + facts + brief + logs).
 */
import { parseFactsJson } from './ingest.js';
import { PACK_COPY_PATH, readPackCopy } from './rulebook/bundleSource.js';

// R11: the Java side names report issues by their rule id (issue.server.down). The viewer's own pages still look
// issues up by the old names, so the ids go back to the old names as the bundle comes in. Words are not touched.
export const REPORT_ID_TO_VIEWER_ID = {
  'issue.server.down': 'SERVER_DOWN',
  'issue.server.abnormal-stop': 'ABNORMAL_STOP',
  'issue.session.attach': 'SESSION_ATTACH',
  'issue.session.attach-historical': 'SESSION_ATTACH_HISTORICAL',
  'issue.memory.oom': 'OOM',
  'issue.memory.oom-heap': 'OOM_HEAP',
  'issue.memory.oom-native': 'OOM_NATIVE',
  'issue.security.backdoor-mod': 'SECURITY_BACKDOOR_MOD',
  'issue.mod.load-failed': 'MOD_LOAD_FAILED',
  'issue.mod.update-conflict': 'MOD_UPDATE_CONFLICT',
  'issue.crash.report-waiting': 'CRASH_REPORT',
  'issue.log.stale': 'LOG_STALE',
  'issue.panel.down': 'PANEL_DOWN',
  'issue.host.manual-reboot': 'MANUAL_REBOOT',
  'issue.backup.not-found': 'BACKUP_NOT_FOUND',
  'issue.backup.not-configured': 'BACKUP_NOT_CONFIGURED',
  'issue.backup.stale': 'BACKUP_STALE',
  'issue.disk.high': 'DISK_HIGH',
  'issue.disk.fill-projected': 'DISK_FILL_PROJECTED',
  'issue.memory.low': 'MEM_LOW',
  'issue.gc.pressure': 'GC_PRESSURE',
  'issue.lag.cant-keep-up': 'TICK_LAG',
  'issue.lag.mspt-now': 'MSPT_HIGH',
  'issue.lag.tps-low': 'TPS_LOW',
  'issue.pregen.dh-stall': 'DH_PREGEN_STALL',
  'issue.pregen.dh-throttle': 'DH_PREGEN_THROTTLE',
  'issue.pregen.chunky-stall': 'CHUNKY_PREGEN_STALL',
  'issue.pregen.chunky-degraded': 'CHUNKY_PREGEN_DEGRADED',
  'issue.pregen.chunky-throttle': 'CHUNKY_PREGEN_THROTTLE',
  'issue.pregen.chunk-errors': 'CHUNK_GEN_DURING_PREGEN',
  'issue.mod.corrupt-jar': 'CORRUPTED_MOD_JAR',
  'issue.config.corrupt': 'CONFIG_CORRUPT',
  'issue.mod.index-stale': 'FORENSICS_INDEX_STALE',
};

export function viewerIssueIds(facts) {
  if (facts && Array.isArray(facts.issues)) {
    for (const issue of facts.issues) {
      if (issue && typeof issue.id === 'string' && REPORT_ID_TO_VIEWER_ID[issue.id]) {
        issue.id = REPORT_ID_TO_VIEWER_ID[issue.id];
      }
    }
  }
  return facts;
}

const MANIFEST_NAMES = ['manifest.json', './manifest.json'];

function normalizePath(path) {
  return path.replace(/\\/g, '/').replace(/^\.\//, '');
}

function decodeEntry(data) {
  return new TextDecoder().decode(data);
}

function findEntry(files, suffix) {
  for (const [path, data] of Object.entries(files)) {
    if (path.endsWith('/')) continue;
    const rel = normalizePath(path);
    if (rel === suffix || rel.endsWith('/' + suffix)) return { path: rel, data };
  }
  return null;
}

function yieldUi() {
  return new Promise((resolve) => {
    if (typeof requestAnimationFrame === 'function') {
      requestAnimationFrame(() => setTimeout(resolve, 0));
    } else {
      setTimeout(resolve, 0);
    }
  });
}

async function loadFflate() {
  return import('../vendor/fflate/fflate.esm.js');
}

function collectByPrefix(files, prefix) {
  const out = [];
  for (const [path, data] of Object.entries(files)) {
    if (path.endsWith('/')) continue;
    const rel = normalizePath(path);
    if (!rel.startsWith(prefix)) continue;
    const name = rel.split('/').pop();
    const isGzip = name.endsWith('.gz');
    if (isGzip) {
      out.push({ name: rel, content: '', compressed: true, raw: data });
    } else if (name.endsWith('.log') || name.endsWith('.txt')) {
      out.push({ name: rel, content: decodeEntry(data), compressed: false, raw: data });
    }
  }
  out.sort((a, b) => a.name.localeCompare(b.name));
  return out;
}

export function decompressLogEntry(entry, gunzipSync) {
  if (!entry) return '';
  if (entry._decompressed) return entry.content || '';
  entry._decompressed = true;
  if (!entry.compressed || !entry.raw || !gunzipSync) {
    return entry.content || '';
  }
  try {
    entry.content = new TextDecoder().decode(gunzipSync(entry.raw));
  } catch {
    entry.content = '(Could not decompress this log file.)';
  }
  return entry.content;
}

function allLogEntries(bundleLogs) {
  return [
    ...(bundleLogs.regular || []),
    ...(bundleLogs.debug || []),
    ...(bundleLogs.crashes || []),
  ];
}

async function decompressBundleLogs(bundleLogs, gunzipSync, onProgress) {
  const pending = allLogEntries(bundleLogs).filter((f) => f.compressed && !f.content);
  if (!pending.length) return;
  for (let i = 0; i < pending.length; i += 1) {
    const entry = pending[i];
    onProgress?.({
      phase: 'decompress',
      index: i + 1,
      total: pending.length,
      file: entry.name.split('/').pop(),
    });
    decompressLogEntry(entry, gunzipSync);
    if (i % 2 === 1) await yieldUi();
  }
}

/**
 * @param {ArrayBuffer} zipBuffer
 * @param {(update: { title?: string, detail?: string } | string) => void} [onProgress]
 */
export async function ingestDrBundle(zipBuffer, onProgress) {
  const report = (title, detail) => {
    if (typeof onProgress === 'function') {
      if (typeof title === 'string') onProgress({ title, detail });
      else onProgress(title);
    }
  };

  report('Unpacking zip archive…', 'Reading files from the DR bundle');
  await yieldUi();

  const { unzipSync, gunzipSync } = await loadFflate();
  const files = unzipSync(new Uint8Array(zipBuffer));

  report('Reading manifest and report…');
  await yieldUi();

  let manifestText = null;
  for (const key of MANIFEST_NAMES) {
    if (files[key]) {
      manifestText = decodeEntry(files[key]);
      break;
    }
  }
  if (!manifestText) {
    const entry = findEntry(files, 'manifest.json');
    if (entry) manifestText = decodeEntry(entry.data);
  }
  if (!manifestText) {
    throw new Error('Not a Watchtower DR bundle — missing manifest.json');
  }

  let manifest;
  try {
    manifest = JSON.parse(manifestText);
  } catch (e) {
    throw new Error(`Invalid manifest.json: ${e.message}`);
  }
  if (!manifest.bundle_version && !manifest.facts) {
    throw new Error('Unrecognized DR bundle manifest');
  }

  const factsName = manifest.facts || findFactsName(files);
  if (!factsName) throw new Error('DR bundle missing facts JSON');
  const factsEntry = findEntry(files, factsName.split('/').pop()) || findEntry(files, factsName);
  if (!factsEntry) throw new Error(`Facts file not found in bundle: ${factsName}`);
  const facts = viewerIssueIds(parseFactsJson(decodeEntry(factsEntry.data)));

  let brief = '';
  const briefName = manifest.brief;
  if (briefName) {
    const briefEntry = findEntry(files, briefName.split('/').pop()) || findEntry(files, briefName);
    if (briefEntry) brief = decodeEntry(briefEntry.data);
  }

  const bundleLogs = {
    regular: collectByPrefix(files, 'logs/regular/'),
    debug: collectByPrefix(files, 'logs/debug/'),
    crashes: collectByPrefix(files, 'crash-reports/'),
  };

  const gzipPending = allLogEntries(bundleLogs).filter((f) => f.compressed && !f.content).length;
  if (gzipPending > 0) {
    await decompressBundleLogs(bundleLogs, gunzipSync, ({ index, total, file }) => {
      report(`Decompressing logs (${index}/${total})…`, file);
    });
  } else {
    report('Preparing log files…');
    await yieldUi();
  }

  const warnings = [];
  if (!bundleLogs.regular.length && !bundleLogs.debug.length && !bundleLogs.crashes.length) {
    warnings.push('Bundle contains no log files under logs/ or crash-reports/.');
  }

  // The server's saved official rulebook copy, when the pack carries one. It is read here and used by
  // runAnalysis only when its version is higher than the shipped one. The .sig file is not checked.
  let rulebook = null;
  const copyEntry = findEntry(files, PACK_COPY_PATH);
  if (copyEntry) {
    try {
      rulebook = readPackCopy(copyEntry.data, gunzipSync);
    } catch (e) {
      warnings.push(`The rulebook copy in this pack was ignored: ${e.message}`);
    }
  }

  const correlation = manifest.sessions
    || facts.optional?.dr_log_correlation
    || [];

  if (Array.isArray(correlation)) {
    const logsOnly = correlation.filter((s) => s.correlation_status === 'logs_only').length;
    if (logsOnly > 0) {
      warnings.push(`${logsOnly} restart attempt(s) show a startup failure but no crash report was saved.`);
    }
  }

  report('Building analysis…');
  await yieldUi();

  return { facts, brief, bundleLogs, manifest, warnings, correlation, gunzipSync, rulebook };
}

function findFactsName(files) {
  for (const path of Object.keys(files)) {
    const rel = normalizePath(path);
    if (rel.includes('watchtower-facts-') && rel.endsWith('.json')) return rel;
  }
  return null;
}

export function isDrBundleZip(fileList) {
  return fileList?.length === 1 && fileList[0].name?.toLowerCase().endsWith('.zip');
}

export { loadFflate, yieldUi };
