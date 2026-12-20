import { test } from 'node:test';
import assert from 'node:assert/strict';
import { redactText, redactLogResult } from './excerptRedaction.js';
import { parseCrashReport } from './crashScanner.js';
import { analyzeModIssues } from './modIssueAdvisor.js';
import { fatalCrashRow, useFatalLines } from './logFatalCrash.js';
import { loadBuiltinBundle } from './rulebook/bundleSource.js';

const DIRTY = 'failed at 203.0.113.7 in C:\\Users\\alice\\x while Setting user: Bob';
const WANT = ['[IP_REDACTED]', 'C:\\Users\\[USER]\\x', 'Setting user: <player>'];

function assertClean(text, where) {
  const s = String(text);
  for (const w of WANT) assert.ok(s.includes(w), `${where} lacks ${w}: ${s}`);
  for (const bad of ['203.0.113.7', 'alice', 'Bob']) assert.ok(!s.includes(bad), `${where} leaks ${bad}: ${s}`);
}

test('excerptsAreRedacted', async () => {
  // text helper keeps line breaks
  assertClean(redactText(`${DIRTY}\n${DIRTY}`), 'redactText');

  // crash report fields shown in the viewer
  const report = parseCrashReport(`${DIRTY}\nDescription: ${DIRTY}\nCaused by: java.lang.Error: ${DIRTY}\n`, 'crash-x.txt', null);
  assertClean(report.quote, 'crash quote');
  assertClean(report.description, 'crash description');
  assertClean(report.caused_by, 'crash caused_by');

  // mod advice sample line
  const out = analyzeModIssues({ mod_log_errors: [{ mod_id: 'examplemod', total: 3, by_category: { mod_load_failed: 3 }, sample_line: DIRTY }] }, undefined, await loadBuiltinBundle());
  assert.ok(out.recommendations.length);
  assertClean(out.recommendations[0].sample_line, 'advice sample_line');

  // log scan result shown on the report and mods tab
  const res = redactLogResult({
    minecraft: { last_log_line: DIRTY, oom_evidence: [{ time: null, line: DIRTY }] },
    modLogErrors: [{ mod_id: 'm', sample_line: DIRTY, sample_lines: [DIRTY, DIRTY] }],
  });
  assertClean(res.minecraft.last_log_line, 'last_log_line');
  assertClean(res.minecraft.oom_evidence[0].line, 'oom line');
  assertClean(res.modLogErrors[0].sample_line, 'mod error sample_line');
  assertClean(res.modLogErrors[0].sample_lines[1], 'mod error sample_lines');

  // log-only crash row excerpt
  const book = await loadBuiltinBundle();
  useFatalLines(book.lists);
  const row = fatalCrashRow([
    '[28Nov2026 10:00:00.000] [main/INFO] [cpw.mods.modlauncher.Launcher/MODLAUNCHER]: ModLauncher starting: java version 21',
    `[28Nov2026 10:00:01.100] [main/ERROR] [FMLLoader/]: Mod examplemod requires azurelib 2.3.0 or above ${DIRTY}`,
  ], false);
  assertClean(row.log_excerpt, 'fatal excerpt');
});

test('mapRenderAndChunkGenLinesAreRedacted', () => {
  const res = redactLogResult({
    minecraft: { chunk_gen: { last_line: DIRTY } },
    mapRender: { active: true, source: 'squaremap', last_line: DIRTY },
    chunk_gen: { last_line: DIRTY },
  });
  assertClean(res.mapRender.last_line, 'map_render last_line');
  assertClean(res.chunk_gen.last_line, 'chunk_gen last_line');
  assertClean(res.minecraft.chunk_gen.last_line, 'minecraft chunk_gen last_line');
});

test('stackFramesAndModFileAreRedacted', () => {
  const text = [
    'Description: Exception in server tick loop',
    'java.lang.Error: boom',
    '\tat com.example.Foo.bar(C:\\Users\\alice\\x\\Foo.java:12)',
    '\t\tMod File: C:\\Users\\alice\\x\\examplemod.jar',
    '',
  ].join('\n');
  const r = parseCrashReport(text, 'crash-x.txt', null);
  assert.ok(r.stack_frames?.length, 'a frame is parsed');
  assert.ok(!JSON.stringify(r.stack_frames).includes('alice'), 'frame location leaks');
  assert.ok(!String(r.mod_file || '').includes('alice'), 'mod_file leaks');
  assert.ok(JSON.stringify(r.stack_frames).includes('[USER]'));
});

// An address that sits at the length cut must not survive as a half token.
test('redactBeforeCut', async () => {
  const pad = (n) => 'x'.repeat(n);
  const ip = '203.0.113.7';
  const lineWith = (at) => `[28Nov2026 10:00:05.000] [main/ERROR] [mod/]: ${pad(at)} ${ip} tail`;
  const prefix = '[28Nov2026 10:00:05.000] [main/ERROR] [mod/]: '.length;
  const leak = (s) => /203\.0/.test(String(s));
  const { scanLogs } = await import('./logScanner.js');
  // OOM line cut at 200, last line cut at 300
  const oom = `[28Nov2026 10:00:05.000] [main/ERROR] [mod/]: java.lang.OutOfMemoryError: ${pad(200 - prefix - 27 - 6)} ${ip} tail`;
  const r1 = scanLogs([{ name: 'logs/latest.log', content: oom }], {});
  assert.ok(r1.minecraft.oom_evidence.length, 'oom line seen');
  redactLogResult(r1);
  assert.ok(!leak(r1.minecraft.oom_evidence[0].line), `oom cut leak: ${r1.minecraft.oom_evidence[0].line}`);
  const last = lineWith(300 - prefix - 3);
  const r2 = scanLogs([{ name: 'logs/latest.log', content: last }], {});
  redactLogResult(r2);
  assert.ok(!leak(r2.minecraft.last_log_line), `last line cut leak: ${r2.minecraft.last_log_line}`);
  // mod error sample cut at 200
  const modLine = `[28Nov2026 10:00:05.000] [main/ERROR] [examplemod/]: Failed to load ${pad(120)} ${ip} tail`;
  const r3 = scanLogs([{ name: 'logs/latest.log', content: modLine }], {});
  redactLogResult(r3);
  for (const row of r3.modLogErrors) assert.ok(!leak(row.sample_line), `mod sample cut leak: ${row.sample_line}`);
  // crash report quote cut at 200
  const q = parseCrashReport(`${pad(194)} ${ip} tail\nDescription: x\n`, 'c.txt', null);
  assert.ok(!leak(q.quote), `quote cut leak: ${q.quote}`);
});
