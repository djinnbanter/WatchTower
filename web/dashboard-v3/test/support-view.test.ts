import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import type { WireSupportCatalog } from '../src/api/wire.gen';
import { ApiError } from '../src/api/client';
import { customAnswerLine, customFromPreset, estimateCustom, leftOutLine, packSummaryLine, presetLeftOut, presetZipped } from '../src/pages/support/custom';
import {
  ALWAYS_INCLUDED_FILES,
  DISCORD_LIMIT,
  EMAIL_LIMIT,
  METER_SPAN,
  MB,
  REDACTION_BODY,
  SUPPORT_PRESETS,
  answerLine,
  buildCatalog,
  buildLabel,
  composeBlocked,
  composePayload,
  defaultSelection,
  discordSummary,
  doneLine,
  estimateBytes,
  fitsLine,
  gateWarnings,
  loaderSubline,
  packLine,
  packSize,
  partRows,
  plainMessage,
  presetSize,
  qualityGatePayload,
  serverZipName,
  sizeMeters,
  stampText,
  supportErrorText,
  zipName,
} from '../src/pages/support/view';

// Sat 31 Oct 2026 21:46 UTC, the SAMPLE.md moment.
const NOW = Date.parse('2026-10-31T21:46:00Z');
const ZONE = 'UTC';

type Options = WireSupportCatalog['presets'][number]['options'];

/** SupportComposeOptions.forPreset (core/report/support/SupportComposeOptions.java:175-250), as toJson sends it. */
function opts(preset: string, over: Partial<Options> = {}): Options {
  return {
    all_evidence: false,
    category: 'server',
    crash_files: [],
    crash_last_n: 0,
    hide_player_names: false,
    include_boot_excerpt: false,
    include_conf: true,
    include_crashes: false,
    include_jvm_flags: false,
    include_latest_log_tail: true,
    include_live_history: false,
    include_mods_list: true,
    include_rollups: true,
    include_server_properties: false,
    include_server_toml: true,
    include_snapshot: false,
    include_spark: false,
    include_state: false,
    live_history_minutes: 60,
    log_tail_lines: 2000,
    logs: [{ file: 'latest.log', mode: 'TAIL', tail_lines: 2000 }],
    max_crash_bytes_each: 2 * MB,
    max_crash_files: 5,
    max_log_bytes_total: 50 * MB,
    max_spark_bytes: 8 * MB,
    max_zip_evidence_bytes: 100 * MB,
    note: '',
    preset,
    quality_gate_override: false,
    rollups_hours: 24,
    spark_paths: [],
    ...over,
  };
}

const CATALOG: WireSupportCatalog = {
  bundle_version: 3,
  soft_budget_bytes: 25 * MB,
  hard_budget_bytes: 100 * MB,
  presets: [
    { id: 'QUICK', options: opts('QUICK') },
    {
      id: 'SERVER_TRIAGE',
      options: opts('SERVER_TRIAGE', {
        log_tail_lines: 5000,
        include_spark: true,
        include_crashes: true,
        crash_last_n: 3,
        include_boot_excerpt: true,
        include_snapshot: true,
        rollups_hours: 168,
        logs: [
          { file: 'latest.log', mode: 'TAIL', tail_lines: 5000 },
          { file: 'stderr.log', mode: 'TAIL', tail_lines: 2000 },
          { file: 'stderr_stream.log', mode: 'TAIL', tail_lines: 2000 },
        ],
      }),
    },
    { id: 'WATCHTOWER_BUG', options: opts('WATCHTOWER_BUG', { include_crashes: true, crash_last_n: 1, include_state: true, include_jvm_flags: true }) },
    {
      id: 'FULL_EVIDENCE',
      options: opts('FULL_EVIDENCE', {
        log_tail_lines: 5000,
        include_spark: true,
        include_crashes: true,
        crash_last_n: 5,
        include_boot_excerpt: true,
        include_state: true,
        include_jvm_flags: true,
        include_server_properties: true,
        include_snapshot: true,
        include_live_history: true,
        live_history_minutes: 0,
        rollups_hours: 168,
        logs: [{ file: 'latest.log', mode: 'TAIL', tail_lines: 5000 }],
      }),
    },
  ],
  logs: [
    { name: 'latest.log', size: 6 * MB, mtime: 1793483100, gz: false },
    { name: 'stderr.log', size: 40000, mtime: 1793483100, gz: false },
    { name: 'stderr_stream.log', size: 12000, mtime: 1793483100, gz: false },
  ],
  crashes: [
    { file: 'crash-b.txt', label: 'Crash on 21 Oct', mtime: 1792568850, size: 166912 },
    { file: 'crash-a.txt', label: 'Crash on 28 Oct', mtime: 1793160669, size: 184320 },
  ],
  spark: [{ name: 'heap-summary.sparkprofile', size: 2516582, mtime: 1793482800, source_path: 'config/spark/heap-summary.sparkprofile' }],
  hangs: [],
  rulebook: [],
  stores: {
    live_history: { present: true, size: 31457280 },
    ops_cache: { present: true, size: 4194304 },
    performance_rollups: { present: true, size: 9437184 },
    server_properties: { present: true, size: 1264 },
    server_toml: { present: false },
    snapshot: { present: true, size: 524288 },
    state: { present: true, size: 65536 },
    watchtower_conf: { present: true, size: 2048, mtime: 1792900000 },
  },
};

const cat = buildCatalog(CATALOG);

test('presets: four, in board order, with the board words', () => {
  assert.deepEqual(SUPPORT_PRESETS.map((p) => p.id), ['QUICK', 'SERVER_TRIAGE', 'WATCHTOWER_BUG', 'FULL_EVIDENCE']);
  assert.deepEqual(SUPPORT_PRESETS.map((p) => p.label), ['Quick', 'Server issue', 'WatchTower bug', 'Full evidence']);
  assert.equal(SUPPORT_PRESETS[0]!.hint, 'The log and your settings. Small, for a first question.');
});

test('buildCatalog sorts crashes newest first and survives a missing catalog', () => {
  assert.deepEqual(cat.crashes.map((c) => c.file), ['crash-a.txt', 'crash-b.txt']);
  const empty = buildCatalog(undefined);
  assert.deepEqual(empty.logs, []);
  assert.deepEqual(empty.presets, {});
  assert.equal(estimateBytes(empty, 'QUICK', { logs: true, crashes: true, spark: true, records: true }), 20 * 1024);
});

test('defaultSelection follows the options the server sends for each preset', () => {
  assert.deepEqual(defaultSelection(cat, 'QUICK'), { logs: true, crashes: false, spark: false, records: true });
  assert.deepEqual(defaultSelection(cat, 'SERVER_TRIAGE'), { logs: true, crashes: true, spark: true, records: true });
  assert.deepEqual(defaultSelection(cat, 'WATCHTOWER_BUG'), { logs: true, crashes: true, spark: false, records: true });
  assert.deepEqual(defaultSelection(cat, 'FULL_EVIDENCE'), { logs: true, crashes: true, spark: true, records: true });
});

test('packSize: whole KB under 1 MB, one decimal of MB above', () => {
  assert.equal(packSize(0), '1 KB');
  assert.equal(packSize(400 * 1024), '400 KB');
  assert.equal(packSize(MB), '1.0 MB');
  assert.equal(packSize(1.5 * MB), '1.5 MB');
  assert.equal(packSize(Number.NaN), '0 KB');
});

test('size meter: 30 MB scale, ticks at 10 and 25 MB, yellow over Discord', () => {
  assert.equal(METER_SPAN, 30 * MB);
  const small = sizeMeters(1.5 * MB);
  assert.equal(small.total, '1.5 MB');
  assert.equal(small.fillPct, 5);
  assert.equal(small.over, false);
  assert.deepEqual(small.ticks, [
    { label: 'Discord 10 MB', pct: 33.3 },
    { label: 'Email 25 MB', pct: 83.3 },
  ]);
  assert.match(small.aria, /^Pack size 1\.5 MB\. Discord usually takes up to 10 MB, email 25 MB\.$/);
  // At the limits: exactly 10 MB is not over; one byte past it is.
  assert.equal(sizeMeters(DISCORD_LIMIT).over, false);
  assert.equal(sizeMeters(DISCORD_LIMIT + 1).over, true);
  assert.equal(sizeMeters(DISCORD_LIMIT).fillPct, 33.3);
  assert.equal(sizeMeters(EMAIL_LIMIT).fillPct, 83.3);
  // Past the scale the fill stops at the end of the bar.
  assert.equal(sizeMeters(100 * MB).fillPct, 100);
});

test('answer sentence: three variants at the limits', () => {
  assert.equal(fitsLine(DISCORD_LIMIT), 'It should fit on Discord.');
  assert.equal(fitsLine(DISCORD_LIMIT + 1), 'Too big for Discord, but it should fit in an email.');
  assert.equal(fitsLine(EMAIL_LIMIT), 'Too big for Discord, but it should fit in an email.');
  assert.equal(fitsLine(EMAIL_LIMIT + 1), 'Too big for Discord and most email.');
  assert.equal(answerLine('QUICK', 1.5 * MB), 'Quick pack, about 1.5 MB. It should fit on Discord.');
  assert.equal(answerLine('FULL_EVIDENCE', 12 * MB), 'Full evidence pack, about 12.0 MB. Too big for Discord, but it should fit in an email.');
});

test('per-row sizes and words for the Quick preset', () => {
  const rows = partRows(cat, 'QUICK', defaultSelection(cat, 'QUICK'), NOW, ZONE);
  assert.deepEqual(rows.map((r) => r.id), ['logs', 'crashes', 'spark', 'records']);
  const by = Object.fromEntries(rows.map((r) => [r.id, r]));
  assert.equal(by.logs!.files, 'latest.log, last 2,000 lines');
  assert.equal(by.logs!.sizeText, '313 KB'); // 2000 lines at 160 bytes, below the 6 MB file
  assert.equal(by.crashes!.on, false);
  assert.equal(by.crashes!.sizeText, 'left out');
  assert.equal(by.spark!.sizeText, 'left out');
  assert.equal(by.spark!.what, 'Listed by name only. The profiles themselves are never put in the zip.');
  assert.equal(by.records!.files, 'watchtower.conf, watchtower-server.toml, mod list, 1 day of performance');
  // conf 2 KB + rollups 9 MB
  assert.equal(by.records!.bytes, 2048 + 9437184);
});

test('server issue preset: grouped log files, last three crashes by date, Spark line', () => {
  const rows = partRows(cat, 'SERVER_TRIAGE', defaultSelection(cat, 'SERVER_TRIAGE'), NOW, ZONE);
  const by = Object.fromEntries(rows.map((r) => [r.id, r]));
  assert.equal(by.logs!.files, 'latest.log, last 5,000 lines; stderr.log and stderr_stream.log, last 2,000 each');
  // Only two crashes are on disk, so "the last 3" reads as the two there are.
  assert.equal(by.crashes!.what, 'The last 2: Wed 28 Oct 04:11, Wed 21 Oct 07:47.');
  assert.equal(by.crashes!.files, 'crash-reports/');
  assert.equal(by.crashes!.bytes, 184320 + 166912);
  assert.equal(by.spark!.files, 'spark-profiles.txt, 1 profile from 21:40 today');
  assert.match(by.records!.files, /7 days of performance, the startup lines, a performance snapshot$/);
});

test('turning a row off drops it from the estimate and reads "left out"', () => {
  const all = { logs: true, crashes: true, spark: true, records: true };
  const full = estimateBytes(cat, 'SERVER_TRIAGE', all, NOW, ZONE);
  const noRecords = estimateBytes(cat, 'SERVER_TRIAGE', { ...all, records: false }, NOW, ZONE);
  assert.ok(noRecords < full);
  const rows = partRows(cat, 'SERVER_TRIAGE', { ...all, records: false }, NOW, ZONE);
  assert.equal(rows.find((r) => r.id === 'records')!.sizeText, 'left out');
  // Nothing on: only the fixed files and the ops cache remain.
  assert.equal(estimateBytes(cat, 'QUICK', { logs: false, crashes: false, spark: false, records: false }, NOW, ZONE), 20 * 1024 + 4194304);
});

test('a preset card shows its own default size', () => {
  assert.equal(presetSize(cat, 'QUICK', NOW, ZONE), packSize(estimateBytes(cat, 'QUICK', defaultSelection(cat, 'QUICK'), NOW, ZONE)));
});

test('a missing log file reads as not found, not as a size', () => {
  const noLogs = buildCatalog({ ...CATALOG, logs: [] });
  const r = partRows(noLogs, 'QUICK', defaultSelection(noLogs, 'QUICK'), NOW, ZONE).find((x) => x.id === 'logs')!;
  assert.equal(r.files, 'No log file found on disk');
  assert.equal(r.bytes, 0);
});

test('viewer and an admin without the capability are blocked; owner and a capable admin are not', () => {
  assert.equal(composeBlocked({ role: 'viewer', can_compose_support: false }).state, 'viewer');
  assert.equal(composeBlocked({ role: 'viewer', can_compose_support: false }).line, 'Viewers can’t build packs.');
  assert.equal(composeBlocked({ role: 'admin', can_compose_support: false }).state, 'no_capability');
  assert.equal(composeBlocked({ role: 'admin', can_compose_support: true }).state, 'ok');
  assert.equal(composeBlocked({ role: 'owner', can_compose_support: true }).state, 'ok');
  assert.equal(composeBlocked(undefined).state, 'viewer');
});

test('payload carries only keys the server reads, and the row switches change them', () => {
  const quick = composePayload(cat, 'QUICK', defaultSelection(cat, 'QUICK'));
  for (const dead of ['include_logs', 'include_ops', 'include_settings', 'log_mode']) assert.equal(dead in quick, false, dead);
  assert.equal(quick.preset, 'QUICK');
  assert.equal(quick.include_crashes, false);
  assert.equal(quick.quality_gate_override, false);
  assert.equal(quick.hide_player_names, false);

  const off = composePayload(cat, 'SERVER_TRIAGE', { logs: false, crashes: false, spark: false, records: false });
  assert.equal(off.include_latest_log_tail, false);
  assert.deepEqual(off.logs, []);
  assert.equal(off.include_crashes, false);
  assert.equal(off.include_spark, false);
  for (const k of ['include_conf', 'include_server_toml', 'include_mods_list', 'include_rollups', 'include_snapshot', 'include_boot_excerpt']) assert.equal(off[k], false, k);

  // Quick has no crash count; turning crashes on asks for the last three.
  const crashy = composePayload(cat, 'QUICK', { logs: true, crashes: true, spark: false, records: true });
  assert.equal(crashy.include_crashes, true);
  assert.equal(crashy.crash_last_n, 3);

  assert.equal(composePayload(cat, 'QUICK', defaultSelection(cat, 'QUICK'), true).quality_gate_override, true);
  assert.equal(qualityGatePayload(cat, 'QUICK', defaultSelection(cat, 'QUICK')).quality_gate_override, false);
});

test('quality gate: only warn rows speak, each with a short head and the server words', () => {
  const w = gateWarnings({
    checks: [
      { id: 'log_present', status: 'pass', message: 'Log file present for this pack.', required: false },
      { id: 'crash_if_relevant', status: 'warn', message: 'This pack type usually needs a crash report — pick one if the incident crashed.', required: false },
      { id: 'incident_window', status: 'warn', message: 'Pack the log after the crash.', required: false },
      { id: 'hang_dump', status: 'skip', message: 'No hang.', required: false },
      { id: 'something_new', status: 'warn', message: 'Odd.', required: false },
    ],
  });
  assert.deepEqual(w.map((x) => x.head), ['No crash report picked.', 'The log may not cover the crash.', 'Check this pack.']);
  assert.equal(w[0]!.body, 'This pack type usually needs a crash report, pick one if the incident crashed.');
  assert.deepEqual(gateWarnings(undefined), []);
  assert.deepEqual(gateWarnings({ checks: [] }), []);
  assert.equal(plainMessage('a \u2014 b \u2013 c'), 'a, b, c');
});

test('button words follow the phase', () => {
  assert.equal(buildLabel('idle'), 'Download zip');
  assert.equal(buildLabel('checking'), 'Building…');
  assert.equal(buildLabel('building'), 'Building…');
  assert.equal(buildLabel('warned'), 'Build anyway');
  assert.equal(buildLabel('done'), 'Build again');
});

test('done line and zip names', () => {
  assert.equal(doneLine('watchtower-support-20261031T214800Z.zip', 1.5 * MB), 'Saved watchtower-support-20261031T214800Z.zip, 1.5 MB, to your downloads.');
  assert.equal(serverZipName('/home/mc/server/watchtower/support/watchtower-support-20261031T214800Z.zip'), 'watchtower-support-20261031T214800Z.zip');
  assert.equal(serverZipName('C:\\srv\\watchtower-support-1.zip'), 'watchtower-support-1.zip');
  assert.equal(serverZipName('/tmp/evil.zip'), undefined);
  assert.equal(serverZipName('/tmp/watchtower-support-../x.zip'), undefined);
  assert.equal(zipName(undefined, 1793486772000), 'watchtower-support-1793486772000.zip');
});

test('summary for Discord and the loader line', () => {
  const sel = { logs: true, crashes: false, spark: false, records: true };
  assert.equal(
    discordSummary('QUICK', sel, 1.5 * MB, { loader: 'NeoForge 21.1.233', port: '8787' }),
    ['**Pack:** Quick', '**Size:** about 1.5 MB', '**Logs:** yes', '**Crashes:** no', '**Spark:** no', '**Settings and records:** yes', '**Loader:** NeoForge 21.1.233', '**Port:** 8787'].join('\n'),
  );
  assert.equal(discordSummary('QUICK', sel, MB, {}).includes('Loader'), false);
  assert.equal(loaderSubline('NeoForge 21.1.233', 8787), 'NeoForge 21.1.233 · :8787');
  assert.equal(loaderSubline('', 8787), ':8787');
  assert.equal(loaderSubline('Fabric', undefined), 'Fabric');
  assert.equal(loaderSubline(undefined, undefined), '');
});

test('pack line and stamp use the account zone', () => {
  assert.equal(stampText(NOW, 'UTC'), 'Sat 31 Oct 21:46');
  assert.equal(packLine('ironvale-mc', NOW, 'UTC'), 'ironvale-mc · Sat 31 Oct 21:46');
  assert.equal(packLine(undefined, NOW, 'UTC'), 'Sat 31 Oct 21:46');
  assert.equal(stampText(NOW, 'Asia/Tokyo'), 'Sun 1 Nov 06:46');
  // A zone the browser does not know falls back instead of throwing.
  assert.equal(stampText(NOW, 'Not/AZone').length > 0, true);
});

test('errors read in plain words', () => {
  assert.equal(supportErrorText(new ApiError(403, '/api/support/compose', '{"error":"capability_required"}')), 'Your account can’t build support packs.');
  assert.match(supportErrorText(new ApiError(409, '/api/support/compose', '{"status":"already_running"}')), /already being built/);
  assert.equal(
    supportErrorText(new ApiError(404, '/api/support/compose', '{"error":"no_data","message":"WatchTower has not finished its first scan yet. Wait a minute, then try Support again."}')),
    'WatchTower has not finished its first scan yet. Wait a minute, then try Support again.',
  );
  assert.match(supportErrorText(new ApiError(0, '/api/support/compose')), /couldn’t be reached/);
  assert.equal(supportErrorText(new Error('compose_failed: Not enough free disk space.')), 'Not enough free disk space.');
  assert.match(supportErrorText(new Error('boom')), /could not be built/);
});

test('redaction copy matches the redactor and the always-included files', () => {
  // RedactionRules hides IPs, UUIDs, secret key values and home folder user names; player names stay unless hidden.
  assert.match(REDACTION_BODY, /IP addresses/);
  assert.match(REDACTION_BODY, /UUIDs/);
  assert.match(REDACTION_BODY, /home folder/);
  assert.match(REDACTION_BODY, /password, token, secret, webhook or API key/);
  assert.match(REDACTION_BODY, /Player names, mod names and the rest of each file path stay in/);
  assert.deepEqual([...ALWAYS_INCLUDED_FILES], ['README.txt', 'manifest.json', 'environment.json']);
});

test('no dash characters in the view copy', async () => {
  const fs = await import('node:fs');
  for (const f of ['src/pages/support/view.ts', 'src/pages/support/SupportPage.tsx', 'src/pages/support/support.css', 'src/pages/support/types.ts', 'src/app/railFooter.ts']) {
    const text = fs.readFileSync(f, 'utf8');
    assert.equal(/[\u2013\u2014]/.test(text), false, f);
  }
});

// ---------------------------------------------------------------------------------------------------------------
// Beta 4: one choice up front, the rest folded
// ---------------------------------------------------------------------------------------------------------------

function ampCatalog(gzCount: number, gzKb: number): WireSupportCatalog {
  const t = 1_800_000_000;
  const gz = Array.from({ length: gzCount }, (_, i) => ({ name: `2026-11-${String(i + 1).padStart(2, '0')}-1.log.gz`, size: gzKb * 1024, mtime: t - (i + 1) * 86400, gz: true }));
  return {
    ...CATALOG,
    logs: [
      { name: 'latest.log', size: 322 * 1024, mtime: t - 120, gz: false },
      { name: 'debug.log', size: 3.9 * MB, mtime: t - 180, gz: false },
      ...gz,
    ],
    crashes: [
      { file: 'crash-2026-11-25_13.29.05-server.txt', label: 'Crash on 25 Nov, 13:29', mtime: t - 20 * 86400, size: 59_352 },
      { file: 'crash-2026-11-25_13.28.06-server.txt', label: 'Crash on 25 Nov, 13:28', mtime: t - 20 * 86400 - 59, size: 59_340 },
      { file: 'crash-2026-11-25_13.08.25-fml.txt', label: 'Mod loading failed on 25 Nov', mtime: t - 20 * 86400 - 1200, size: 3_711 },
    ],
    stores: { ops_cache: { present: true, size: 308_852 }, performance_rollups: { present: true, size: 335_885 }, watchtower_conf: { present: true, size: 3787 } },
  } as WireSupportCatalog;
}

test('Full evidence on the 37 logs of the AMP server stays under 10 MB zipped', () => {
  const a = buildCatalog(ampCatalog(35, 80));
  const c = customFromPreset(a, 'FULL_EVIDENCE');
  assert.equal(Object.values(c.logs).filter((p) => p !== 0).length, 37);
  assert.deepEqual(presetLeftOut(a, 'FULL_EVIDENCE'), []);
  assert.ok(estimateCustom(a, 'FULL_EVIDENCE', c)!.total < 10 * MB);
});

test('when the logs do not fit, the oldest packed logs are left out and the line says how many', () => {
  const a = buildCatalog(ampCatalog(35, 400));
  const left = presetLeftOut(a, 'FULL_EVIDENCE');
  assert.ok(left.length > 0 && left.length < 35);
  const c = customFromPreset(a, 'FULL_EVIDENCE');
  assert.equal(c.logs['latest.log'], 'full');
  assert.ok(estimateCustom(a, 'FULL_EVIDENCE', c)!.total <= 10 * MB);
  assert.ok(left.every((f) => c.logs[f.name] === 0));
  assert.equal(leftOutLine(left.length), `Left out to stay under 10 MB: ${left.length} older logs. Tick them in Choose files if you need them.`);
  assert.equal(leftOutLine(1), 'Left out to stay under 10 MB: 1 older log. Tick it in Choose files if you need it.');
  assert.equal(leftOutLine(0), '');
});

test('one summary line says what is in the pack', () => {
  const a = buildCatalog(ampCatalog(4, 80));
  const c = { ...customFromPreset(a, 'QUICK'), crashMode: 'newest' as const, crashN: 3, rollupsHours: 168 };
  const six = { ...c, logs: Object.fromEntries(a.logs.map((l, i) => [l.name, i < 6 ? ('full' as const) : 0])) };
  assert.equal(packSummaryLine(a, six), 'Has 6 logs, 3 crash reports, performance for 7 days and 3 server details.');
  assert.equal(packSummaryLine(a, { ...six, rollupsHours: 24, crashN: 1 }), 'Has 6 logs, 1 crash report, performance for 1 day and 3 server details.');
  assert.match(packSummaryLine(a, { ...six, details: { ...six.details, include_mods_list: false, include_conf: false, include_server_toml: false } }), /^Has 6 logs, 3 crash reports and performance for 7 days\.$/);
});

test('preset cards show the zipped size', () => {
  const a = buildCatalog(ampCatalog(35, 80));
  assert.match(presetZipped(a, 'QUICK'), /^\d+(\.\d)? (KB|MB)$/);
  assert.equal(customAnswerLine('QUICK', 3.1 * MB), 'Quick pack. About 3.1 MB zipped. Fits on Discord (10 MB).');
  assert.equal(customAnswerLine('CUSTOM', 14 * MB), 'Custom pack. About 14.0 MB zipped. Too big for Discord; fine for email (25 MB).');
  assert.equal(customAnswerLine('CUSTOM', 31 * MB), 'Custom pack. About 31.0 MB zipped. Too big for Discord and most email. Untick some older logs.');
});

test('the support page folds the detail steps and has one build card', () => {
  const page = readFileSync(new URL('../src/pages/support/SupportPage.tsx', import.meta.url), 'utf8');
  assert.ok(page.includes('What is it for?'));
  assert.ok(page.includes('Adjust what goes in'));
  assert.ok(page.includes('Hide player names'));
  assert.ok(!page.includes('1. Start from') && !page.includes('2. What goes in'));
  assert.ok(page.includes('leftOutLine'));
});
